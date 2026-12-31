package com.miguel.benchvideogrpc.processor.remote;

import static com.miguel.benchvideogrpc.utils.ImageUtils.alignDimension;
import static com.miguel.benchvideogrpc.utils.ImageUtils.convertYuvToBitmap;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.util.Log;
import android.view.Choreographer;

import com.miguel.benchvideogrpc.media.VideoEncoder;
import com.miguel.benchvideogrpc.media.VideoSource;
import com.miguel.benchvideogrpc.network.GrpcClient;
import com.miguel.benchvideogrpc.processor.interfaces.ProcessorCallback;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.ByteBuffer;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import io.grpc.stub.StreamObserver;
import videofilter.BenchVideoGrpc;

/**
 * <b>Processador Remoto de Vídeo (Offloading via gRPC).</b>
 * <p>
 * Esta classe é responsável por orquestrar o pipeline de <i>Computational Offloading</i>,
 * transferindo a carga intensiva de processamento de imagens (filtros) para um servidor remoto,
 * enquanto mantém o dispositivo móvel responsável apenas pela codificação e decodificação.
 * </p>
 *
 * <h3>Arquitetura de Comunicação: Stop-and-Wait</h3>
 * <p>
 * Embora o protocolo subjacente utilize um canal gRPC de <i>Streaming Bidirecional</i> para
 * minimizar o overhead de conexão (handshake TLS/TCP), a lógica de aplicação impõe um
 * comportamento estritamente síncrono:
 * </p>
 * <ul>
 * <li><b>Envio:</b> O cliente extrai e envia um frame ($N$).</li>
 * <li><b>Bloqueio:</b> A thread de processamento é pausada ({@code poll}) aguardando resposta.</li>
 * <li><b>Recebimento:</b> O servidor processa e devolve o frame ($N$).</li>
 * <li><b>Continuação:</b> O cliente grava o frame e avança para ($N+1$).</li>
 * </ul>
 *
 * <h3>Justificativa Técnica:</h3>
 * <ul>
 * <li><b>Estabilidade de Memória (Backpressure):</b> Previne que a decodificação local
 * sobrecarregue a rede, evitando {@link OutOfMemoryError} por acúmulo de Bitmaps.</li>
 * <li><b>Sincronia Temporal:</b> Garante que a ordem de gravação no {@link MediaCodec}, sem necessidade de buffer de reordenação.</li>
 *
 * </ul>
 *
 * @author Miguel (BenchVideoGRPC)
 * @version 1.0
 * @since 2025-01
 */
public class RemoteProcessor {

    private static final String TAG = "RemoteProcessor";
    private static final int TIMEOUT_US = 10000;
    private static final int JPEG_QUALITY = 75;
    private static final int FIXED_FPS = 30;
    private static final int MAX_MESSAGE_SIZE = 50 * 1024 * 1024;

    private VideoSource videoSource;
    private VideoEncoder videoEncoder;
    private GrpcClient grpcClient;

    private final AtomicBoolean isRunning = new AtomicBoolean(false);
    private Thread processingThread;

    private ExecutorService productorService;
    private ExecutorService consumerService;
    private volatile long serverProcessingTimeMs = 0;

    private static class FrameData{
        final byte[] jpegData;
        final int frameIndex;
        final boolean isEof;

        FrameData(byte[] jpegData, int frameIndex, boolean isEof){
            this.jpegData = jpegData;
            this.frameIndex = frameIndex;
            this.isEof = isEof;
        }
    }

    /**
     * Inicializa o pipeline de processamento remoto em uma thread dedicada.
     * <p>
     * Este método realiza a limpeza preventiva de recursos (GC e threads anteriores)
     * e instancia o ambiente necessário para a conexão gRPC.
     * </p>
     *
     * @param context    Contexto da aplicação Android.
     * @param inputFile  Arquivo de vídeo de origem (entrada).
     * @param outputFile Arquivo de vídeo de destino (saída).
     * @param host       Endereço IP ou Hostname do servidor de borda/nuvem.
     * @param port       Porta do serviço gRPC.
     * @param filter     Tipo de filtro de imagem a ser aplicado remotamente.
     * @param callback   Interface para comunicação de progresso e resultados com a UI.
     */
    public void iniciar(Context context,
                        File inputFile,
                        File outputFile,
                        String host,
                        int port,
                        BenchVideoGrpc.FilterType filter,
                        ProcessorCallback callback,
                        int queueCapacity) {

        parar();
        System.gc();

        isRunning.set(true);
        BlockingQueue<FrameData> pipelineQueue = new ArrayBlockingQueue<>(queueCapacity);
        processingThread = new Thread(() ->
                executarPipelineSincrono(inputFile, outputFile, host, port, filter, callback, pipelineQueue)
        );
        processingThread.start();
    }

    /**
     * Interrompe forçadamente a execução do pipeline.
     * <p>
     * Sinaliza a flag de controle {@code isRunning}, interrompe a thread de trabalho
     * e aguarda sua finalização (join) para garantir que os codecs de hardware
     * sejam liberados antes de retornar, prevenindo erros de "Codec Busy".
     * </p>
     */
    public void parar() {
        isRunning.set(false);
        if (processingThread != null) {
            try {
                processingThread.interrupt();
                processingThread.join(2000);
            } catch (InterruptedException e) {
                Log.w(TAG, "Thread interrompida durante finalização");
                Thread.currentThread().interrupt();
            }
            processingThread = null;
        }
        liberarRecursos();
    }

    /**
     * Configura o cliente gRPC e os observadores de stream.
     * <p>
     * Responsável por estabelecer a conexão, definir o {@link StreamObserver} de resposta
     * que alimentará a fila de sincronização {@code syncQueue}, e iniciar o loop principal.
     * </p>
     *
     * @param inputFile  Arquivo de entrada.
     * @param outputFile Arquivo de saída.
     * @param host       Host do servidor.
     * @param port       Porta do servidor.
     * @param filter     Filtro selecionado.
     * @param callback   Callback de UI.
     */
    private void executarPipelineSincrono(File inputFile,
                                          File outputFile,
                                          String host,
                                          int port,
                                          BenchVideoGrpc.FilterType filter,
                                          ProcessorCallback callback,
                                          BlockingQueue<FrameData> pipelineQueue) {

        videoSource = new VideoSource();
        grpcClient = new GrpcClient();
        serverProcessingTimeMs = 0;

        JitterRingBuffer jitterRingBuffer = new JitterRingBuffer(pipelineQueue.remainingCapacity() + 10);
        // Obs: Eu estou criando uma margem de segurança (+10) na capacidade da rede
        // para evitar que um frame muito adiantado atropele um atrasado.

        final int[] nextExpectedFrameIndex = {0};

        try {
            videoSource.prepare(inputFile);
            grpcClient.connect(host, port, MAX_MESSAGE_SIZE);

            long durationUs = videoSource.getFormat().containsKey(MediaFormat.KEY_DURATION)
                    ? videoSource.getFormat().getLong(MediaFormat.KEY_DURATION)
                    : 0;

            PipelineContext pipelineContext =
                    new PipelineContext((durationUs > 0) ? (durationUs / 33333) : 1);


            StreamObserver<BenchVideoGrpc.ProcessedChunk> responseObserver =
                    new StreamObserver<BenchVideoGrpc.ProcessedChunk>() {

                        @Override
                        public void onNext(BenchVideoGrpc.ProcessedChunk chunk) {
                            if (chunk.getEof()) {
                                serverProcessingTimeMs = chunk.getServerProcessingTimeMs();
                                finalizarProcessoComSucesso(outputFile, pipelineContext, callback);
                                return;
                            }

                            try {
                                // Capturamos o Index do Frame recem recebido
                                int currentFrameIndex = chunk.getFrameIndex();

                                //Coloca no buffer de reordenação na forma {Index, Frame-Index}
                                jitterRingBuffer.put(currentFrameIndex, chunk.getData().toByteArray());

                                // 2. TENTA LIBERAR A CATRACA
                                while (true) {
                                    // Tenta puxar o próximo frame esperado
                                    byte[] dataToProcess = jitterRingBuffer.takeIfAvailable(nextExpectedFrameIndex[0]);

                                    // Se retornou null, significa que o próximo frame ainda não chegou.
                                    // Sai do while e espera a rede trazer.
                                    if (dataToProcess == null) {
                                        break;
                                    }

                                    // Se achou, salva no vídeo final!
                                    salvarFrameProcessado(outputFile, dataToProcess, pipelineContext);
                                    pipelineContext.framesRecebidos.incrementAndGet();

                                    // Avança a expectativa para o próximo
                                    nextExpectedFrameIndex[0]++;
                                }

                                atualizarUi(callback, pipelineContext, filter);
                            } catch (Exception e) {
                                Log.e(TAG, "Erro ao salvar o frame processado.", e);
                            }
                        }

                        @Override
                        public void onError(Throwable t) {
                            Log.e(TAG, "Erro gRPC", t);
                            parar();
                        }

                        @Override
                        public void onCompleted() {}
                    };

            grpcClient.startStream(responseObserver);

            // Envio do cabeçalho de configuração (Resolução/Filtro)
            int width = videoSource.getFormat().getInteger(MediaFormat.KEY_WIDTH);
            int height = videoSource.getFormat().getInteger(MediaFormat.KEY_HEIGHT);
            grpcClient.sendFrame(new byte[0], filter, -1, width, height);
            // TODO: colocar o N para ser passado e criar a fila aqui

            productorService = Executors.newSingleThreadExecutor();
            consumerService = Executors.newSingleThreadExecutor();

            iniciarThreadProdutora(pipelineQueue);
            iniciarThreadConsumidora(filter, width, height, pipelineContext, pipelineQueue);


        } catch (Exception e) {
            Log.e(TAG, "Erro fatal no pipeline remoto", e);
            liberarRecursos();
            callback.onError(e.getMessage());
        }
    }

    private void iniciarThreadProdutora(BlockingQueue<FrameData> pipelineQueue){
        productorService.submit(() -> {
            MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();
            boolean finished = false;
            int frameIndex = 0;

            try{
                while(!finished && isRunning.get()){
                    alimentarDecoder();

                    int outputIndex = videoSource.getDecoder().dequeueOutputBuffer(bufferInfo, TIMEOUT_US);
                    if(outputIndex >= 0) {
                        if((bufferInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0){
                            finished = true;
                            pipelineQueue.put(new FrameData(null, -1, true));
                        }

                        boolean render = bufferInfo.size != 0;
                        videoSource.getDecoder().releaseOutputBuffer(outputIndex, render);

                        if(render){
                            byte[] jpegData = extrairJpeg();
                            if(jpegData != null){
                                pipelineQueue.put(new FrameData(jpegData, frameIndex++, false));
                            }
                        }
                    }
                }
            }catch (InterruptedException e){
                Thread.currentThread().interrupt();
            }catch (Exception e){
                Log.e(TAG, "Erro no Produtor", e);
                parar();
            }
        });
    }

    private void iniciarThreadConsumidora(BenchVideoGrpc.FilterType filter, int width, int height, PipelineContext context, BlockingQueue<FrameData> pipelineQueue){
        consumerService.submit(() -> {
            try{
                while(isRunning.get()){
                    FrameData data = pipelineQueue.take();

                    if(data.isEof){
                        grpcClient.completeStream();
                        break;
                    }

                    grpcClient.sendFrame(data.jpegData, filter, data.frameIndex, width, height);
                    context.framesEnviados.incrementAndGet();
                }
            } catch (InterruptedException e){
                Thread.currentThread().interrupt();
            } catch (Exception e){
                Log.e(TAG, "Erro no Consumidor", e);
                parar();
            }
        });
    }

    private void finalizarProcessoComSucesso(File outputFile, PipelineContext context, ProcessorCallback callback){
        isRunning.set(false);

        if(productorService != null){
            productorService.shutdown();
        }
        if(consumerService != null){
            consumerService.shutdown();
        }

        liberarRecursos();
        callback.onComplete(
                outputFile,
                context.framesEnviados.get(),
                context.framesRecebidos.get(),
                serverProcessingTimeMs
        );
    }

    /**
     * Executa o ciclo de vida de processamento de cada frame (Core Logic).
     * <p>
     * O fluxo de execução é:
     * <ol>
     * <li>Alimenta o Decoder com dados do arquivo.</li>
     * <li>Extrai a imagem decodificada e converte para JPEG.</li>
     * <li>Envia via gRPC (Send).</li>
     * <li>Bloqueia a thread na {@code syncQueue} (Wait).</li>
     * <li>Recebe a resposta, decodifica o Bitmap e envia para o Encoder.</li>
     * </ol>
     * </p>
     *
     * @throws Exception Se ocorrer timeout de comunicação (servidor não responder em 8s)
     * ou erro crítico de codec.
     */


    /**
     * Extrai a imagem da superfície do Decoder (YUV) e comprime para JPEG.
     * <p>
     * Implementa uma lógica de retentativa (spin-wait) para garantir que o buffer
     * de imagem esteja disponível no {@link android.media.ImageReader}.
     * </p>
     *
     * @return Array de bytes contendo a imagem JPEG ou null em caso de falha.
     */
    private byte[] extrairJpeg() throws Exception {
        Image image = null;
        for (int i = 0; i < 5; i++) {
            image = videoSource.getImageReader().acquireLatestImage();
            if (image != null) break;
            Thread.sleep(2);
        }

        if (image == null) return null;

        try {
            Bitmap bitmap = convertYuvToBitmap(image);
            if (bitmap == null) return null;

            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, baos);
            bitmap.recycle();
            return baos.toByteArray();
        } finally {
            image.close();
        }
    }

    /**
     * Reconstrói o frame processado e o insere no fluxo de codificação.
     * <p>
     * Responsável também pela inicialização  do {@link VideoEncoder}
     * na chegada do primeiro frame válido.
     * </p>
     *
     * @param data Dados da imagem recebidos do servidor (JPEG).
     */
    private void salvarFrameProcessado(File outputFile,
                                       byte[] data,
                                       PipelineContext context) throws Exception {

        Bitmap bitmap = BitmapFactory.decodeByteArray(data, 0, data.length);
        if (bitmap != null) {
            if (videoEncoder == null) {
                int width = alignDimension(bitmap.getWidth());
                int height = alignDimension(bitmap.getHeight());
                int bitrate = (width >= 1920) ? 6000000 : 2000000;

                videoEncoder = new VideoEncoder(
                        outputFile, width, height, FIXED_FPS, bitrate, 1
                );
                videoEncoder.iniciar();
            }

            long pts = context.sequenciaGravacao.getAndIncrement() * 33333L;
            videoEncoder.adicionarFrame(bitmap, pts);
            bitmap.recycle();
        }
    }

    /**
     * Alimenta o buffer de entrada do {@link MediaCodec} (Decoder) com dados do arquivo.
     */
    private void alimentarDecoder() {
        try {
            int index = videoSource.getDecoder().dequeueInputBuffer(TIMEOUT_US);
            if (index >= 0) {
                ByteBuffer buffer = videoSource.getDecoder().getInputBuffer(index);
                int size = videoSource.getExtractor().readSampleData(buffer, 0);

                if (size < 0) {
                    videoSource.getDecoder().queueInputBuffer(
                            index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM
                    );
                } else {
                    videoSource.getDecoder().queueInputBuffer(
                            index, 0, size,
                            videoSource.getExtractor().getSampleTime(), 0
                    );
                    videoSource.getExtractor().advance();
                }
            }
        } catch (Exception ignored) {}
    }

    /**
     * Atualiza a interface do usuário com controle de frequência
     * Evita sobrecarga da thread principal enviando atualizações a cada 200ms.
     */
    private void atualizarUi(ProcessorCallback callback,
                             PipelineContext context,
                             BenchVideoGrpc.FilterType filter) {

        long now = System.currentTimeMillis();
        if (now - context.ultimaAtualizacaoUi > 200) {
            context.ultimaAtualizacaoUi = now;

            int progress = (context.totalFrames > 0)
                    ? (int) ((context.framesRecebidos.get() * 100) / context.totalFrames)
                    : 0;

            String stats = String.format(
                    Locale.getDefault(),
                    "Progresso: %d%%\nTotal: %d\nEnviados: %d | Recebidos: %d",
                    progress,
                    context.totalFrames,
                    context.framesEnviados.get(),
                    context.framesRecebidos.get()
            );

            callback.onProgress("Remoto (" + filter + ")", stats);
        }
    }

    /**
     * Realiza a liberação segura dos recursos de rede e mídia.
     */
    private void liberarRecursos() {
        if (grpcClient != null) {
            grpcClient.shutdown();
            grpcClient = null;
        }
        if (videoEncoder != null) {
            try {
                videoEncoder.finalizar();
            } catch (Exception ignored) {}
            videoEncoder = null;
        }
        if (videoSource != null) {
            try {
                videoSource.release();
            } catch (Exception ignored) {}
            videoSource = null;
        }
    }
}
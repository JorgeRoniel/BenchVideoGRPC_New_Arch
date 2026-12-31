package com.miguel.benchvideogrpc.processor.local;

import static com.miguel.benchvideogrpc.utils.ImageUtils.convertYuvToBitmap;

import android.content.Context;
import android.graphics.Bitmap;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.util.Log;

import com.miguel.benchvideogrpc.media.VideoEncoder;
import com.miguel.benchvideogrpc.media.VideoSource;
import com.miguel.benchvideogrpc.processor.interfaces.ProcessorCallback;

import java.io.File;
import java.nio.ByteBuffer;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import videofilter.BenchVideoGrpc;

/**
 * <b>Processador de Vídeo Local .</b>
 * <p>
 * Gerencia o ciclo de vida completo do processamento de vídeo realizado inteiramente
 * no dispositivo móvel, sem comunicação de rede. Implementa um pipeline síncrono
 * que extrai, decodifica, filtra e re-codifica frames de vídeo.
 * </p>
 * <p>
 * <b>Responsabilidades:</b>
 * <ul>
 * <li>Orquestração de Codecs: Sincroniza o {@link VideoSource} (decoder) com o {@link VideoEncoder}.</li>
 * <li>Aplicação de Filtros: Invoca o {@link LocalFilterService} para processamento de imagem.</li>
 * <li>Controle de Recursos: Gerencia buffers de memória para evitar exceptions e crashes </li>
 * </ul>
 * </p>
 *
 * @author Miguel (BenchVideoGRPC)
 * @version 1.1
 * @since 2025-01
 */
public class LocalProcessor {
    private static final String TAG = "LocalProcessor";

    private static final int TIMEOUT_US = 10000;
    private static final int FIXED_FPS = 30;

    private VideoSource videoSource;
    private VideoEncoder videoEncoder;
    private final LocalFilterService filterService = new LocalFilterService();

    // Controle de Concorrência e Estado
    private final AtomicBoolean isRunning = new AtomicBoolean(false);
    private ExecutorService produtor;
    private ExecutorService consumidor;

    /**
     * Estrutura de dados que viaja na esteira (Fila Bloqueante)
     */
    private static class LocalFrameData {
        final Bitmap bitmap;
        final long pts;
        final boolean isEof;

        LocalFrameData(Bitmap bitmap, long pts, boolean isEof){
            this.bitmap = bitmap;
            this.pts = pts;
            this.isEof = isEof;
        }
    }

    /**
     * Inicia o processamento de vídeo em uma thread dedicada.
     * <p>
     * Este metodo garante que qualquer execução anterior seja interrompida e limpa
     * antes de iniciar uma nova, prevenindo conflitos de hardware .
     * </p>
     *
     * @param context    Contexto da aplicação (para acesso a recursos, se necessário).
     * @param inputFile  Arquivo de vídeo de origem.
     * @param outputFile Arquivo de destino onde o vídeo processado será salvo.
     * @param filter     Tipo de filtro a ser aplicado (ex: {@code GRAYSCALE}, {@code PENCIL}).
     * @param callback   Interface para notificar progresso, sucesso ou erro à UI.
     */
    public void start(Context context, File inputFile, File outputFile, BenchVideoGrpc.FilterType filter, int queueCapacity, ProcessorCallback callback) {

        stop();

        System.gc();

        isRunning.set(true);
        BlockingQueue<LocalFrameData> queue = new ArrayBlockingQueue<>(queueCapacity);

        new Thread(() -> executePipeline(inputFile, outputFile, filter, queue, callback)).start();
    }

    /**
     * Interrompe a execução atual e libera todos os recursos.
     * <p>
     * Este método é bloqueante (síncrono). Ele sinaliza a interrupção para a thread de
     * processamento e aguarda ({@code join}) até que ela termine de fato, garantindo
     * que os codecs de hardware sejam liberados antes de retornar.
     * </p>
     */
    public void stop() {
        isRunning.set(false);

        if(produtor != null) produtor.shutdownNow();
        if(consumidor != null) consumidor.shutdownNow();

        // Garante que os recursos foram liberados para não haver crash
        cleanupResources();
    }

    /**
     * Método principal executado na thread de trabalho .
     * Configura o pipeline, executa o loop de processamento e gerencia exceções globais.
     */
    private void executePipeline(File inputFile, File outputFile, BenchVideoGrpc.FilterType filter, BlockingQueue<LocalFrameData> queue, ProcessorCallback cb) {

        videoSource = new VideoSource();

        try {
            videoSource.prepare(inputFile);

            long durationUs = videoSource.getFormat().containsKey(MediaFormat.KEY_DURATION) ? videoSource.getFormat().getLong(MediaFormat.KEY_DURATION) : 0;
            long totalFramesEstimate = (durationUs > 0) ? (durationUs / 33333) : 1;

            LocalPipelineContext state = new LocalPipelineContext(totalFramesEstimate);

            produtor = Executors.newSingleThreadExecutor();
            consumidor = Executors.newSingleThreadExecutor();

            startProdutor(queue);
            startConsumidor(queue, outputFile, state, filter, cb);


            // Loop principal de processamento frame-a-frame
            //loopProcessing(outputFile, state, filter, cb);

            //cleanupResources(); // Fecha encoder/decoder
            //cb.onComplete(outputFile, state.framesProcessados.get(), state.framesProcessados.get(), 0);

        } catch (Exception e) {
            Log.e(TAG, "Erro Fatal no Pipeline Local", e);
            //cleanupResources();
            stop();
            cb.onError(e.getMessage());
        }
    }

    private void startProdutor(BlockingQueue<LocalFrameData> queue){
        produtor.submit(() -> {
           MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
           boolean inputDone = false;
           boolean outputDone = false;

           try {
               while(!outputDone && isRunning.get()){
                   if(!inputDone) {
                       inputDone = feedDecoder();
                   }
                   outputDone = drainDecoder(queue, info);
               }
           } catch (InterruptedException e){
               Thread.currentThread().interrupt();
           } catch (Exception e){
               Log.e(TAG, "Erro no produtor local", e);
               stop();
           }
        });
    }

    private void startConsumidor(BlockingQueue<LocalFrameData> queue, File outFile, LocalPipelineContext state, BenchVideoGrpc.FilterType filter, ProcessorCallback cb){
        consumidor.submit(() -> {
           try {
               while(isRunning.get()){
                   LocalFrameData data = queue.take();

                   if(data.isEof){
                       cleanupResources();
                       cb.onComplete(outFile, state.framesProcessados.get(), state.framesProcessados.get(), 0);
                       break;
                   }

                   // 1. Aplica o filtro na CPU
                   filterService.apply(data.bitmap, filter);
                   // 2. Salva no vídeo final
                   saveFrame(outFile, data.bitmap, data.pts);
                   // 3. Libera a RAM do Bitmap para não dar OutOfMemory.
                   data.bitmap.recycle();

                   state.framesProcessados.incrementAndGet();
                   updateUi(cb, state, filter);
               }
           } catch (InterruptedException e){
               Thread.currentThread().interrupt();
           } catch (Exception e){
               Log.e(TAG, "Erro no Consumidor Local", e);
               stop();
               cb.onError(e.getMessage());
           }
        });
    }

    /**
     * Lê dados do extrator e envia para o buffer de entrada do decoder.
     * @return true se o fim do arquivo (EOF) foi alcançado.
     */
    private boolean feedDecoder() {
        try {
            int idx = videoSource.getDecoder().dequeueInputBuffer(TIMEOUT_US);
            if (idx < 0) return false;

            ByteBuffer buf = videoSource.getDecoder().getInputBuffer(idx);
            int size = videoSource.getExtractor().readSampleData(buf, 0);

            if (size < 0) {
                videoSource.getDecoder().queueInputBuffer(idx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                return true; // Input acabou
            } else {
                videoSource.getDecoder().queueInputBuffer(idx, 0, size, videoSource.getExtractor().getSampleTime(), 0);
                videoSource.getExtractor().advance();
                return false;
            }
        } catch (Exception e) {
            // Se o decoder falhar, abortamos a entrada mas tentamos salvar o que já foi processado
            Log.w(TAG, "Erro recuperável no feedDecoder: " + e.getMessage());
            return true;
        }
    }

    /**
     * Retira frames prontos do decoder, aplica filtros e codifica.
     * @return true se todos os frames foram processados (Fim do fluxo).
     */
    private boolean drainDecoder(BlockingQueue<LocalFrameData> queue, MediaCodec.BufferInfo info) throws Exception {
        int idx = videoSource.getDecoder().dequeueOutputBuffer(info, TIMEOUT_US);
        if (idx < 0) return false;

        boolean isEof = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
        boolean doRender = (info.size != 0);

        videoSource.getDecoder().releaseOutputBuffer(idx, doRender);

        if (doRender) {
            Bitmap bmp = extrairBitmap();
            if (bmp != null) {
                // Joga na Fila! Faz backpressure se a fila estiver cheia.
                queue.put(new LocalFrameData(bmp, info.presentationTimeUs, false));
            }
        }

        if (isEof) {
            // Manda a "Pílula de Veneno" para o consumidor saber que acabou
            queue.put(new LocalFrameData(null, 0, true));
            return true;
        }

        return false;
    }

    private Bitmap extrairBitmap() throws Exception {
        Image img = null;
        try {
            for(int i=0; i<10; i++) {
                img = videoSource.getImageReader().acquireLatestImage();
                if(img != null) break;
                Thread.sleep(2);
            }
            if (img == null) return null;

            Bitmap bmp = convertYuvToBitmap(img);
            img.close();
            return bmp;
        } catch (Exception e) {
            if (img != null) img.close();
            throw e;
        }
    }

    /**
     * Processa um único frame de vídeo: YUV -> Bitmap -> Filtro -> YUV -> Encoder.
     */
    private void processSingleFrame(File outFile, LocalPipelineContext state, BenchVideoGrpc.FilterType filter, long pts) throws Exception {
        Image img = null;
        try {

            for(int i=0; i<10; i++) {
                img = videoSource.getImageReader().acquireLatestImage();
                if(img != null) break;
                Thread.sleep(2);
            }

            if (img == null) return;

            Bitmap bmp = convertYuvToBitmap(img);
            img.close();
            img = null;

            if (bmp != null) {

                filterService.apply(bmp, filter);

                saveFrame(outFile, bmp, pts);

                state.framesProcessados.incrementAndGet();
                bmp.recycle(); // Libera memória imediatamente para evitar erros e crashs que estão ocorrendo
            }
        } catch (Exception e) {
            if (img != null) img.close();
            throw e;
        }
    }

    /**
     * Inicializa o encoder  e grava o frame processado.
     */
    private void saveFrame(File outFile, Bitmap bmp, long pts) throws Exception {
        if (videoEncoder == null) {

            int w = alignDimension(bmp.getWidth());
            int h = alignDimension(bmp.getHeight());

            // Define bitrate baseado na resolução
            int bitrate = (w >= 1920) ? 6000000 : 2000000;

            videoEncoder = new VideoEncoder(outFile, w, h, FIXED_FPS, bitrate, 1);
            videoEncoder.iniciar();
        }
        videoEncoder.adicionarFrame(bmp, pts);
    }

    /**
     * Notifica a interface do usuário sobre o progresso, com limitação de frequência
     */
    private void updateUi(ProcessorCallback cb, LocalPipelineContext state, BenchVideoGrpc.FilterType filter) {
        long now = System.currentTimeMillis();
        // Atualiza UI no máximo a cada 200ms para não sobrecarregar a thread principal
        if (now - state.ultimaAtualizacaoUi > 200) {
            state.ultimaAtualizacaoUi = now;
            int pct = (state.totalFrames > 0) ? (int)((state.framesProcessados.get() * 100) / state.totalFrames) : 0;
            cb.onProgress("Local (" + filter + ")", String.format(Locale.getDefault(), "Progresso: %d%%\nTotal frames: %d", pct, state.totalFrames));
        }
    }

    /**
     * Libera todos os recursos de hardware e memória de forma segura.
     */
    private void cleanupResources() {

        if (videoEncoder != null) {
            try { videoEncoder.finalizar(); } catch (Exception e) { Log.w(TAG, "Erro limpar encoder", e); }
            videoEncoder = null;
        }

        if (videoSource != null) {
            try { videoSource.release(); } catch (Exception e) { Log.w(TAG, "Erro limpar source", e); }
            videoSource = null;
        }

        System.gc();
    }

    /**
     * Ajusta dimensões para o múltiplo de 16 mais próximo (arredondamento para baixo).
     * Necessário para compatibilidade com encoders H.264 antigos ou rígidos.
     */
    private int alignDimension(int size) {
        return (size / 16) * 16;
    }
}
package com.tcc.miguel.benchvideogrpc;

import com.google.protobuf.ByteString;
import io.grpc.Server;
import io.grpc.ServerBuilder;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import videofilter.BenchVideoGrpc;
import videofilter.BenchVideoGrpc.ProcessedChunk;
import videofilter.BenchVideoGrpc.VideoChunk;
import videofilter.BenchVideoGrpc.FilterType;
import videofilter.VideoFilterGrpc;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

public class Main {

    private static final Logger logger = Logger.getLogger(Main.class.getName());
    private static final int PORT = 50051;

    public static void main(String[] args) throws IOException, InterruptedException {

        int numberOfWorkers = Runtime.getRuntime().availableProcessors();
        int queueCapacity = 10;

        // Configura o servidor gRPC com limite de mensagem aumentado (50MB)
        Server server = ServerBuilder.forPort(PORT)
                .addService(new VideoFilterImpl(numberOfWorkers, queueCapacity))
                .maxInboundMessageSize(50 * 1024 * 1024)
                .build();

        server.start();
        logger.info("Servidor Java iniciado na porta " + PORT);
        server.awaitTermination();
    }

    static class VideoFilterImpl extends VideoFilterGrpc.VideoFilterImplBase {

        private final int workerCount;
        private final int queueCapacity;

        public VideoFilterImpl(int workerCount, int queueCapacity){
            this.workerCount = workerCount;
            this.queueCapacity = queueCapacity;
        }

        @Override
        public StreamObserver<VideoChunk> process(StreamObserver<ProcessedChunk> responseObserver) {

            // Variáveis para métricas
            AtomicLong totalProcessingTimeNs = new AtomicLong(0);
            AtomicInteger framesProcessed = new AtomicInteger(0);

            //Definição da Fila Bloqueante e Pool de Workers
            ArrayBlockingQueue<VideoChunk> taskQueue = new ArrayBlockingQueue<>(queueCapacity);
            ExecutorService workersPool = Executors.newFixedThreadPool(workerCount);
            List<Future<?>> workerTasks = new ArrayList<>(workerCount);

            for(int i = 0; i < workerCount; i++){
                workerTasks.add(workersPool.submit(() -> {
                   try {
                        while(!Thread.currentThread().isInterrupted()){

                            VideoChunk chunk = taskQueue.take();
                            if (chunk.getEof()) {
                                break;
                            }
                            byte[] inputBytes = chunk.getData().toByteArray();

                            if (inputBytes.length == 0){
                                continue;
                            }

                            // =============================================================
                            // INÍCIO DA MÉTRICA (Engloba Decode + Filtro + Encode)
                            // =============================================================
                            long startProcessing = System.nanoTime();

                            // 1. Decodificação (Decode)
                            BufferedImage img = ImageIO.read(new ByteArrayInputStream(inputBytes));

                            if (img != null) {
                                int w = img.getWidth();
                                int h = img.getHeight();

                                // 2. Conversão para Raw Bytes
                                byte[] rawData = bufferedImageToRgbaBytes(img);

                                // 3. Aplicação do Filtro
                                byte[] processedData = applySelectedFilter(rawData, w, h, chunk.getFilter());

                                // 4. Reconversão para Imagem
                                BufferedImage processedImg = rgbaBytesToBufferedImage(processedData, w, h);

                                // 5. Codificação (Encode)
                                // Usando 0.75f para igualar a qualidade 75 do Go
                                byte[] outputBytes = compressJpegHighQuality(processedImg, 0.75f);

                                // =============================================================
                                // FIM DA MÉTRICA
                                // =============================================================
                                long durationNs = System.nanoTime() - startProcessing;
                                totalProcessingTimeNs.addAndGet(durationNs);
                                framesProcessed.incrementAndGet();

                                // Envia resposta do frame (ServerProcessingTimeMs é 0 para frames individuais)
                                ProcessedChunk response = ProcessedChunk.newBuilder()
                                        .setData(ByteString.copyFrom(outputBytes))
                                        .setLargura(w)
                                        .setAltura(h)
                                        .setFmt("JPEG")
                                        .setFrameIndex(chunk.getFrameIndex())
                                        .setEof(false)
                                        .setServerProcessingTimeMs(0)
                                        .build();

                                synchronized (responseObserver) {
                                    if (!Thread.currentThread().isInterrupted()) {
                                        responseObserver.onNext(response);
                                    }
                                }
                            }
                        }
                   } catch (InterruptedException e){
                       Thread.currentThread().interrupt();
                   } catch (Exception e) {
                       throw new RuntimeException(e);
                   }
                }));
            }

            return new StreamObserver<>() {

                @Override
                public void onNext(VideoChunk chunk) {
                    if (chunk.getEof()) return;

                    try {
                        // O Boss só faz isso: recebe da rede e joga na fila.
                        // Se a fila estiver cheia, ele trava aqui, fazendo backpressure na rede!
                        taskQueue.put(chunk);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }

                @Override
                public void onError(Throwable t) {
                    logger.warning("Erro no stream: " + t.getMessage());
                    workersPool.shutdownNow();
                }

                @Override
                public void onCompleted() {
                    try {
                        // Sinaliza o encerramento após os frames já enfileirados.
                        VideoChunk poisonPill = VideoChunk.newBuilder().setEof(true).build();
                        for (int i = 0; i < workerCount; i++) {
                            if (!taskQueue.offer(poisonPill, 30, TimeUnit.SECONDS)) {
                                throw new TimeoutException("Fila de frames não foi esvaziada");
                            }
                        }

                        workersPool.shutdown();
                        if (!workersPool.awaitTermination(30, TimeUnit.SECONDS)) {
                            throw new TimeoutException("Workers não finalizaram");
                        }

                        // Não envia EOF de sucesso caso algum worker tenha falhado.
                        for (Future<?> workerTask : workerTasks) {
                            workerTask.get();
                        }

                        long totalProcessTimeMs = totalProcessingTimeNs.get() / 1_000_000;
                        logger.info("Processamento finalizado.");
                        logger.info("Frames Processados: " + framesProcessed.get());
                        logger.info("Tempo TOTAL (Decode+Filtro+Encode): " + totalProcessTimeMs + " ms");

                        ProcessedChunk finalChunk = ProcessedChunk.newBuilder()
                                .setEof(true)
                                .setFrameIndex(-1)
                                .setServerProcessingTimeMs(totalProcessTimeMs)
                                .build();

                        synchronized (responseObserver) {
                            responseObserver.onNext(finalChunk);
                            responseObserver.onCompleted();
                        }
                    } catch (InterruptedException e) {
                        workersPool.shutdownNow();
                        Thread.currentThread().interrupt();
                        synchronized (responseObserver) {
                            responseObserver.onError(Status.CANCELLED.withCause(e).asRuntimeException());
                        }
                    } catch (TimeoutException e) {
                        workersPool.shutdownNow();
                        logger.warning(e.getMessage());
                        synchronized (responseObserver) {
                            responseObserver.onError(Status.DEADLINE_EXCEEDED
                                    .withDescription(e.getMessage()).asRuntimeException());
                        }
                    } catch (ExecutionException e) {
                        workersPool.shutdownNow();
                        logger.warning("Erro ao processar frames: " + e.getCause());
                        synchronized (responseObserver) {
                            responseObserver.onError(Status.INTERNAL
                                    .withCause(e.getCause()).asRuntimeException());
                        }
                    }
                }
            };
        }

        // ======================
        // FILTROS
        // ======================

        private byte[] applySelectedFilter(byte[] data, int w, int h, FilterType type) {
            // Assume que a classe Filters existe no mesmo pacote ou importada
            switch (type) {
                case PENCIL:
                    return Filters.applyPencil(data, w, h, 15);
                case GRAYSCALE:
                default:
                    return Filters.applyGrayscale(data, w, h);
            }
        }

        // ======================
        // UTILITÁRIOS DE IMAGEM
        // ======================

        private byte[] bufferedImageToRgbaBytes(BufferedImage image) {
            int width = image.getWidth();
            int height = image.getHeight();
            // Garante leitura correta dos pixels
            int[] pixels = image.getRGB(0, 0, width, height, null, 0, width);

            byte[] bytes = new byte[pixels.length * 4];

            for (int i = 0; i < pixels.length; i++) {
                int p = pixels[i];
                // Extrai ARGB (BufferedImage.TYPE_INT_ARGB / RGB)
                // A ordem aqui depende de como seu Filters.java espera (geralmente RGBA ou ARGB)
                // Mantendo a lógica anterior que parecia ser ARGB -> Bytes sequenciais
                bytes[i * 4]     = (byte) ((p >> 16) & 0xFF); // R
                bytes[i * 4 + 1] = (byte) ((p >> 8) & 0xFF);  // G
                bytes[i * 4 + 2] = (byte) (p & 0xFF);         // B
                bytes[i * 4 + 3] = (byte) ((p >> 24) & 0xFF); // A
            }
            return bytes;
        }

        private BufferedImage rgbaBytesToBufferedImage(byte[] data, int w, int h) {
            BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            int[] pixels = new int[w * h];

            for (int i = 0; i < pixels.length; i++) {
                int r = data[i * 4] & 0xFF;
                int g = data[i * 4 + 1] & 0xFF;
                int b = data[i * 4 + 2] & 0xFF;
                // Reconstrói o int ARGB (Alpha fixo em 255/0xFF se não for usado transparência)
                pixels[i] = (0xFF << 24) | (r << 16) | (g << 8) | b;
            }

            image.setRGB(0, 0, w, h, pixels, 0, w);
            return image;
        }

        private byte[] compressJpegHighQuality(BufferedImage image, float quality) throws IOException {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();

            // Obtém writers para JPG
            Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpg");
            if (!writers.hasNext()) {
                throw new IllegalStateException("Nenhum writer JPEG disponível");
            }

            ImageWriter writer = writers.next();
            try (ImageOutputStream ios = ImageIO.createImageOutputStream(baos)) {
                writer.setOutput(ios);

                ImageWriteParam param = writer.getDefaultWriteParam();
                if (param.canWriteCompressed()) {
                    param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                    param.setCompressionQuality(quality); // Define qualidade (0.75f = 75%)
                }

                writer.write(null, new IIOImage(image, null, null), param);
                writer.dispose();
            }
            return baos.toByteArray();
        }
    }
}
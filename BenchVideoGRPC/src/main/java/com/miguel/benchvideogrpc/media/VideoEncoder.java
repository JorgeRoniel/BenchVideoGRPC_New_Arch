package com.miguel.benchvideogrpc.media;

import android.graphics.Bitmap;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.os.Build;
import android.util.Log;

import java.io.File;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * <b>Gerenciador de Codificação de Vídeo.</b>
 * <p>
 * Esta classe encapsula a complexidade da API de baixo nível {@link MediaCodec} e {@link MediaMuxer} do Android.
 * É responsável por converter sequências de imagens {@link Bitmap} (ARGB) para o formato YUV420,
 * codificá-las usando o encoder de hardware disponível no dispositivo e muxá-las em um contêiner MP4.
 * </p>
 * <p>
 * <b>Características Principais:</b>
 * <ul>
 * <li>Conversão de espaço de cor nativa (Java) de ARGB para YUV420 (NV12/I420).</li>
 * <li>Gerenciamento síncrono de buffers de entrada e saída. Pois foi a única forma de conseguir realizar sem erros e crashes </li>
 * </ul>
 * </p>
 *
 * @author Miguel (BenchVideoGRPC)
 * @version 1.0
 * @since 2025-01
 */
public class VideoEncoder {

    private static final String TAG = "VideoEncoder";
    private static final String MIME_TYPE = "video/avc";

    private final File saidaMp4;
    private final int width;
    private final int height;
    private final int fps;
    private final int bitrate;
    private final int iFrameIntervalSec;

    private MediaCodec encoder;
    private MediaMuxer muxer;
    private int videoTrackIndex = -1;
    private boolean muxerStarted = false;
    private long frameIndex = 0;
    private long ptsPerFrameUs;
    private final AtomicInteger droppedFramesCount = new AtomicInteger(0);

    // Buffers reutilizáveis para evitar alocação excessiva de memória e evitar exceptions e erros em potencial
    private byte[] yuvBuffer;
    private int[] argbBuffer;
    private int colorFormatNegotiated = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible;

    /**
     * Construtor da classe. Inicializa as configurações, mas não aloca recursos de hardware.
     *
     * @param saidaMp4          Arquivo {@link File} onde o vídeo MP4 será gravado.
     * @param width             Largura do vídeo em pixels (deve ser suportada pelo codec).
     * @param height            Altura do vídeo em pixels.
     * @param fps               Taxa de quadros por segundo (Frames Per Second).
     * @param bitrate           Taxa de bits alvo para a codificação (em bits/s).
     * @param iFrameIntervalSec Intervalo entre keyframes (I-Frames) em segundos.
     */
    public VideoEncoder(File saidaMp4, int width, int height, int fps, int bitrate, int iFrameIntervalSec) {
        this.saidaMp4 = saidaMp4;
        this.width = width;
        this.height = height;
        this.fps = fps;
        this.bitrate = bitrate;
        this.iFrameIntervalSec = iFrameIntervalSec;
        this.ptsPerFrameUs = 1_000_000L / Math.max(1, fps);
        // Pré-aloca buffers baseados na resolução para performance
        this.yuvBuffer = new byte[width * height * 3 / 2];
        this.argbBuffer = new int[width * height];
    }

    /**
     * Configura e inicia o {@link MediaCodec} e o {@link MediaMuxer}.
     * <p>
     * Este método negocia o formato de cor com o hardware do dispositivo e prepara
     * o encoder para receber dados.
     * </p>
     *
     * @throws Exception Se houver falha na criação do codec, configuração do formato ou criação do muxer.
     */
    public void iniciar() throws Exception {
        MediaFormat format = MediaFormat.createVideoFormat(MIME_TYPE, width, height);
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
        format.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
        format.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, iFrameIntervalSec);

        encoder = MediaCodec.createEncoderByType(MIME_TYPE);
        try {
            MediaCodecInfo.CodecCapabilities caps = encoder.getCodecInfo().getCapabilitiesForType(MIME_TYPE);
            colorFormatNegotiated = pickColorFormat(caps);
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, colorFormatNegotiated);
        } catch (Exception e) {
            Log.w(TAG, "Falha ao negociar cor, utilizando default.", e);
        }

        encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        encoder.start();

        muxer = new MediaMuxer(saidaMp4.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        muxerStarted = false;
        videoTrackIndex = -1;
        frameIndex = 0;
        droppedFramesCount.set(0);
    }

    /**
     * Adiciona um frame ao fluxo de codificação.
     * <p>
     * Este método realiza as seguintes operações sequenciais:
     * <ol>
     * <li>Redimensionamento do bitmap (se necessário) para corresponder à resolução do vídeo.</li>
     * <li>Conversão do espaço de cor de RGB (Android Bitmap) para YUV (Exigido pelo Codec).</li>
     * <li>Envio dos dados brutos para o buffer de entrada do {@link MediaCodec}.</li>
     * <li>Drenagem dos buffers de saída para o {@link MediaMuxer}.</li>
     * </ol>
     * </p>
     * <p>
     * <b>Nota:</b> Este método é utilizado pelo {@code RemoteProcessor} e respeita timestamps externos.
     * </p>
     *
     * @param bmp                O {@link Bitmap} contendo a imagem a ser codificada.
     * @param presentationTimeUs O timestamp de apresentação deste frame em microssegundos.
     * @throws IllegalStateException Se o encoder não tiver sido iniciado previamente.
     * @throws Exception             Se ocorrer erro durante o redimensionamento ou acesso aos buffers do codec.
     */
    public void adicionarFrame(Bitmap bmp, long presentationTimeUs) throws Exception {
        if (encoder == null) throw new IllegalStateException("Encoder não iniciado. Chame iniciar() primeiro.");

        // 1. Resize se necessário (garantia de estabilidade)
        Bitmap src = bmp;
        if (bmp.getWidth() != width || bmp.getHeight() != height) {
            Bitmap scaled = Bitmap.createScaledBitmap(bmp, width, height, true);
            scaled.getPixels(argbBuffer, 0, width, 0, 0, width, height);
            if (scaled != bmp) scaled.recycle();
        } else {
            bmp.getPixels(argbBuffer, 0, width, 0, 0, width, height);
        }

        // 2. Conversão ARGB -> YUV (Software calculation)
        if (colorFormatNegotiated == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar) {
            ARGBtoI420Fast(argbBuffer, yuvBuffer, width, height);
        } else {
            ARGBtoNV12Fast(argbBuffer, yuvBuffer, width, height);
        }

        // 3. Envio para o Codec com timestamp VIRTUAL
        queueInputBlocking(yuvBuffer, presentationTimeUs);

        // 4. Salvar dados processados no arquivo
        drainOutput(false);
        frameIndex++;

        if (src != bmp) src.recycle();
    }

    /**
     * Finaliza a sessão de codificação.
     * <p>
     * Envia um sinal de fim de fluxo (EOS - End Of Stream) para o encoder,
     * aguarda o processamento dos últimos buffers pendentes e libera
     * todos os recursos de hardware e arquivos.
     * </p>
     *
     * @throws Exception Se ocorrer erro durante o fechamento do muxer ou codec.
     */
    public void finalizar() throws Exception {
        if (encoder == null) return;
        try {
            int inIndex = -1;
            while (inIndex < 0) {
                inIndex = encoder.dequeueInputBuffer(10_000);
                if (inIndex >= 0) {
                    ByteBuffer ib = getInputBuffer(encoder, inIndex);
                    ib.clear();
                    // Sinaliza o fim do stream para o codec
                    encoder.queueInputBuffer(inIndex, 0, 0, frameIndex * ptsPerFrameUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                } else {
                    drainOutput(false);
                }
            }
            // Drena os últimos bytes restantes
            drainOutput(true);
        } finally {
            releaseResources();
        }
    }

    /**
     * Libera recursos do sistema de forma segura.
     * Garante que o encoder e o muxer sejam parados e liberados, evitando memory leaks.
     */
    private void releaseResources() {
        if (encoder != null) {
            try {
                encoder.stop();
                encoder.release();
            } catch (Exception e) {
                Log.e(TAG, "Erro ao liberar encoder", e);
            }
            encoder = null;
        }
        if (muxer != null) {
            try {
                if (muxerStarted) muxer.stop();
                muxer.release();
            } catch (Exception e) {
                Log.e(TAG, "Erro ao liberar muxer", e);
            }
            muxer = null;
        }
    }

    /**
     * Envia dados YUV para o buffer de entrada do Codec de forma bloqueante.
     * Aguarda até que um buffer de entrada esteja disponível.
     *
     * @param data  Array de bytes contendo a imagem em formato YUV.
     * @param ptsUs Timestamp de apresentação em microssegundos.
     */
    private void queueInputBlocking(byte[] data, long ptsUs) {
        int inIndex = -1;
        while (inIndex < 0) {
            inIndex = encoder.dequeueInputBuffer(10_000); // Timeout de 10ms
            if (inIndex < 0) drainOutput(false); // Tenta drenar saída enquanto espera entrada
        }
        ByteBuffer ib = getInputBuffer(encoder, inIndex);
        ib.clear();
        ib.put(data);
        encoder.queueInputBuffer(inIndex, 0, data.length, ptsUs, 0);
    }

    /**
     * Extrai dados codificados do encoder e escreve no muxer (arquivo MP4).
     *
     * @param endOfStream Indica se devemos esperar até o último byte (true) ou apenas o que estiver pronto (false).
     */
    private void drainOutput(boolean endOfStream) {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        while (true) {
            int outIndex = encoder.dequeueOutputBuffer(info, 1_000);
            if (outIndex == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!endOfStream) break; // Se não é fim de stream, sai e volta depois
            } else if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (!muxerStarted) {
                    MediaFormat newFormat = encoder.getOutputFormat();
                    videoTrackIndex = muxer.addTrack(newFormat);
                    muxer.start();
                    muxerStarted = true;
                }
            } else if (outIndex >= 0) {
                ByteBuffer ob = getOutputBuffer(encoder, outIndex);
                if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) info.size = 0;
                if (info.size > 0 && muxerStarted) {
                    ob.position(info.offset);
                    ob.limit(info.offset + info.size);
                    muxer.writeSampleData(videoTrackIndex, ob, info);
                }
                encoder.releaseOutputBuffer(outIndex, false);
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
            }
        }
    }

    // Wrappers para compatibilidade entre versões de API Android
    private static ByteBuffer getInputBuffer(MediaCodec c, int idx) {
        return (Build.VERSION.SDK_INT >= 21) ? c.getInputBuffer(idx) : c.getInputBuffers()[idx];
    }

    private static ByteBuffer getOutputBuffer(MediaCodec c, int idx) {
        return (Build.VERSION.SDK_INT >= 21) ? c.getOutputBuffer(idx) : c.getOutputBuffers()[idx];
    }

    /**
     * Seleciona o formato de cor mais adequado suportado pelo hardware.
     * Prefere formatos Planar ou Semi-Planar.
     */
    private static int pickColorFormat(MediaCodecInfo.CodecCapabilities caps) {
        for (int c : caps.colorFormats) {
            if (c == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar ||
                    c == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420PackedSemiPlanar) return c;
        }
        return MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible;
    }

    /**
     * Converte um buffer de pixels ARGB (int[]) para YUV420 Semi-Planar (NV12).
     * <p>
     * Algoritmo otimizado para execução em CPU.
     * </p>
     *
     * @param argb   Buffer de entrada ARGB.
     * @param out    Buffer de saída (será preenchido).
     * @param width  Largura da imagem.
     * @param height Altura da imagem.
     */
    private static void ARGBtoNV12Fast(int[] argb, byte[] out, int width, int height) {

        int frameSize = width * height;
        int yIndex = 0;
        int uvIndex = frameSize;
        int index = 0;
        for (int j = 0; j < height; j++) {
            for (int i = 0; i < width; i++) {
                int c = argb[index++];
                int R = (c >> 16) & 0xff;
                int G = (c >> 8) & 0xff;
                int B = c & 0xff;

                // Conversão padrão ITU-R BT.601
                int Y = ((66 * R + 129 * G + 25 * B + 128) >> 8) + 16;
                out[yIndex++] = (byte) (Y < 16 ? 16 : (Y > 255 ? 255 : Y));

                // Subamostragem de Croma (4:2:0)
                if ((j & 1) == 0 && (i & 1) == 0) {
                    int U = ((-38 * R - 74 * G + 112 * B + 128) >> 8) + 128;
                    int V = ((112 * R - 94 * G - 18 * B + 128) >> 8) + 128;
                    out[uvIndex++] = (byte) (U < 0 ? 0 : (U > 255 ? 255 : U));
                    out[uvIndex++] = (byte) (V < 0 ? 0 : (V > 255 ? 255 : V));
                }
            }
        }
    }

    /**
     * Converte ARGB para I420 (wrapper para NV12 nesta implementação simplificada).
     */
    private static void ARGBtoI420Fast(int[] argb, byte[] out, int width, int height) {
        ARGBtoNV12Fast(argb, out, width, height);
    }
}
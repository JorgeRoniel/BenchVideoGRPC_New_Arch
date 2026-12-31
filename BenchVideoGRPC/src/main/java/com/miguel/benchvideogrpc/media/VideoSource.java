package com.miguel.benchvideogrpc.media;

import android.graphics.ImageFormat;
import android.media.ImageReader;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import java.io.File;
import java.io.IOException;
import android.media.MediaCodecList;
import android.media.MediaCodecInfo;

public class VideoSource {
    private MediaExtractor extractor;
    private MediaCodec decoder;
    private ImageReader imageReader;
    private MediaFormat format;

    public void prepare(File inputFile) throws IOException {
        extractor = new MediaExtractor();
        extractor.setDataSource(inputFile.getAbsolutePath());

        int trackIndex = selectVideoTrack(extractor);
        if (trackIndex < 0) throw new RuntimeException("Vídeo não encontrado.");

        extractor.selectTrack(trackIndex);
        format = extractor.getTrackFormat(trackIndex);

        int width = format.getInteger(MediaFormat.KEY_WIDTH);
        int height = format.getInteger(MediaFormat.KEY_HEIGHT);
        String mime = format.getString(MediaFormat.KEY_MIME);

        // 1. FORÇA O FORMATO FLEXÍVEL PARA A CPU CONSEGUIR LER OS BYTES
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);

        imageReader = ImageReader.newInstance(width, height, ImageFormat.YUV_420_888, 2);

        // 2. BUSCA UM DECODIFICADOR DE SOFTWARE (Bypass da placa de vídeo)
        String softwareCodecName = null;
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            MediaCodecList codecList = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
            for (MediaCodecInfo info : codecList.getCodecInfos()) {
                // isSoftwareOnly() garante que o processamento será feito na CPU
                if (!info.isEncoder() && info.isSoftwareOnly()) {
                    for (String type : info.getSupportedTypes()) {
                        if (type.equalsIgnoreCase(mime)) {
                            softwareCodecName = info.getName();
                            break;
                        }
                    }
                }
                if (softwareCodecName != null) break;
            }
        }

        // RETRY LOOP: Tenta obter o decoder até 5 vezes
        int retries = 0;
        while (retries < 5) {
            try {
                // 3. USA O DECODIFICADOR DE SOFTWARE SE ENCONTRADO
                if (softwareCodecName != null) {
                    decoder = MediaCodec.createByCodecName(softwareCodecName);
                } else {
                    // Fallback de segurança
                    decoder = MediaCodec.createDecoderByType(mime);
                }

                decoder.configure(format, imageReader.getSurface(), null, 0);
                decoder.start();
                return; // Sucesso!

            } catch (Exception e) {
                retries++;
                // Limpa tentativa falha
                if (decoder != null) { try { decoder.release(); } catch (Exception ex) {} decoder = null; }

                if (retries >= 5) throw new IOException("Hardware de vídeo ocupado ou incompatível. Erro: " + e.getMessage());

                // Espera exponencial: 200ms, 400ms, 800ms...
                try { Thread.sleep(200 * retries); } catch (InterruptedException ex) { break; }
            }
        }
    }

    public void release() {
        if (decoder != null) { try { decoder.stop(); decoder.release(); } catch (Exception e) {} decoder = null; }
        if (extractor != null) { extractor.release(); extractor = null; }
        if (imageReader != null) { imageReader.close(); imageReader = null; }
    }

    public MediaExtractor getExtractor() { return extractor; }
    public MediaCodec getDecoder() { return decoder; }
    public ImageReader getImageReader() { return imageReader; }
    public MediaFormat getFormat() { return format; }

    private int selectVideoTrack(MediaExtractor e) {
        for (int i = 0; i < e.getTrackCount(); i++) {
            if (e.getTrackFormat(i).getString(MediaFormat.KEY_MIME).startsWith("video/")) return i;
        }
        return -1;
    }
}
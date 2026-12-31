package com.miguel.benchvideogrpc.utils;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.graphics.YuvImage;
import android.media.Image;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

/**
 * <b>Utilitários de Manipulação de Imagem em Baixo Nível.</b>
 * <p>
 * Esta classe fornece métodos estáticos para conversão entre formatos de cor de vídeo
 * (YUV) e formatos de imagem de sistema (Bitmap/ARGB). É fundamental para a ponte
 * entre a API de Codecs de Vídeo ({@link android.media.MediaCodec}) e a API de
 * Gráficos do Android.
 * </p>
 * <p>
 * <b>Desafios Técnicos Abordados:</b>
 * <ul>
 * <li>Alinhamento de dimensões para compatibilidade com encoders de hardware.</li>
 * </ul>
 * </p>
 *
 * @author Miguel (BenchVideoGRPC)
 * @version 1.0
 * @since 2025-01
 */
public class ImageUtils {

    /**
     * Converte um objeto {@link Image} (geralmente no formato YUV) para um {@link Bitmap} Android.
     * <p>
     * O processo de conversão envolve a "achatamento" dos três planos de cor (Y, U, V)
     * em um único array de bytes no formato NV21, seguido de uma compressão JPEG em memória
     * e posterior decodificação para Bitmap.
     * </p>
     * <p>
     * <b>Nota de Desempenho:</b> Esta operação é intensiva em CPU devido à cópia de memória
     * byte-a-byte e à etapa de compressão/descompressão JPEG.
     * </p>
     *
     * @param image O objeto Image obtido do ImageReader ou MediaCodec.
     * @return Um Bitmap ARGB pronto para exibição ou processamento, ou null em caso de erro.
     */
    public static Bitmap convertYuvToBitmap(Image image) {
        try {
            Image.Plane[] planes = image.getPlanes();
            int w = image.getWidth();
            int h = image.getHeight();

            ByteBuffer yBuffer = planes[0].getBuffer();
            ByteBuffer uBuffer = planes[1].getBuffer();
            ByteBuffer vBuffer = planes[2].getBuffer();

            int yRowStride = planes[0].getRowStride();
            int uvRowStride = planes[1].getRowStride();
            int uvPixelStride = planes[1].getPixelStride();

            byte[] nv21 = new byte[w * h * 3 / 2];

            int yPos = 0;
            for (int row = 0; row < h; row++) {
                yBuffer.position(row * yRowStride);
                yBuffer.get(nv21, yPos, w);
                yPos += w;
            }

            int uvPos = w * h;
            int uvHeight = h / 2;
            byte[] rowBuffer = new byte[uvRowStride];

            for (int row = 0; row < uvHeight; row++) {
                vBuffer.position(row * uvRowStride);
                uBuffer.position(row * uvRowStride);

                int len = Math.min(uvRowStride, vBuffer.remaining());
                vBuffer.get(rowBuffer, 0, len);

                for (int col = 0; col < w / 2; col++) {
                    int vVal = rowBuffer[col * uvPixelStride];
                    byte uVal = uBuffer.get(row * uvRowStride + col * uvPixelStride);
                    nv21[uvPos++] = (byte) vVal;
                    nv21[uvPos++] = uVal;
                }
            }

            YuvImage yuvImage = new YuvImage(nv21, ImageFormat.NV21, w, h, null);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            yuvImage.compressToJpeg(new Rect(0, 0, w, h), 100, out);
            byte[] imageBytes = out.toByteArray();

            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inMutable = true;
            return BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.length, options);

        } catch (Exception e) {
            System.out.println(e.getMessage());
            return null;
        }
    }

    /**
     * Ajusta uma dimensão para garantir que seja par.
     * <p>
     * A maioria dos codificadores de vídeo (H.264/AVC) opera com subamostragem de croma 4:2:0,
     * exigindo que a largura e a altura sejam múltiplos de 2 (ou 16, idealmente) para evitar
     * corrupção de memória ou artefatos visuais (linhas verdes).
     * </p>
     *
     * @param dim A dimensão original (largura ou altura).
     * @return O valor par mais próximo (arredondado para baixo).
     */
    public static int alignDimension(int dim) {
        return (dim % 2 != 0) ? dim - 1 : dim;
    }
}
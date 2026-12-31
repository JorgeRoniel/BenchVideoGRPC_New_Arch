package com.miguel.benchvideogrpc.utils;

import android.graphics.Bitmap;

/**
 * <b>Biblioteca de Filtros de Processamento de Imagem.</b>
 * <p>
 * Esta classe utilitária implementa algoritmos de manipulação de matrizes de pixels para
 * simular cargas de trabalho computacionalmente intensivas (CPU-Bound).
 * </p>
 * <p>
 * <b>Algoritmos Implementados:</b>
 * <ul>
 * <li><b>Grayscale (Escala de Cinza):</b> Operação aritmética simples de média por pixel.</li>
 * <li><b>Pencil Sketch (Efeito Lápis):</b> Pipeline complexo envolvendo convolução (Gaussian Blur),
 * descoloração e detecção de bordas (Sobel Operator).</li>
 * </ul>
 * </p>
 * <p>
 * <b>Nota de Desempenho:</b> As operações são realizadas pixel-a-pixel na CPU, iterando sobre
 * arrays inteiros.
 * </p>
 *
 * @author Miguel (BenchVideoGRPC)
 * @version 1.0
 * @since 2025-01
 */
public class FilterUtils {

    /**
     * Aplica um filtro de escala de cinza utilizando a média aritmética dos canais RGB.
     * <p>
     * <i>Fórmula:</i> I = (R + G + B) / 3
     * </p>
     *
     * @param bmp O Bitmap de entrada (será modificado in-place).
     */
    public static void applyAverageGrayScale(Bitmap bmp) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int[] pixels = new int[w * h];
        bmp.getPixels(pixels, 0, w, 0, 0, w, h);

        for (int i = 0; i < pixels.length; i++) {
            int c = pixels[i];
            int a = c & 0xFF000000;
            int r = (c >> 16) & 0xFF;
            int g = (c >> 8) & 0xFF;
            int b = c & 0xFF;

            int avg = (r + g + b) / 3;
            pixels[i] = a | (avg << 16) | (avg << 8) | avg;
        }
        bmp.setPixels(pixels, 0, w, 0, 0, w, h);
    }

    /**
     * Aplica um efeito artístico de "Esboço a Lápis" (Pencil Sketch).
     * <p>
     * Este método encadeia três operações pesadas sequencialmente:
     * <ol>
     * <li><b>Gaussian Blur:</b> Redução de ruído para suavizar a imagem.</li>
     * <li><b>Grayscale:</b> Remoção de informações de crominância.</li>
     * <li><b>Sobel Edge Detection:</b> Detecção de gradientes de intensidade (bordas) com inversão de cor.</li>
     * </ol>
     * </p>
     *
     * @param bmp O Bitmap de entrada (será modificado in-place).
     */
    public static void applyPencil(Bitmap bmp) {
        applyGaussianBlur(bmp);
        applyAverageGrayScale(bmp);
        applySobelInternal(bmp, -1, true);
    }

    /**
     * Implementação interna do Operador de Sobel para detecção de bordas.
     * <p>
     * Calcula a magnitude do gradiente de intensidade em cada pixel usando kernels de convolução
     * 3x3 para os eixos X e Y.
     * </p>
     *
     * @param bmp       Bitmap de entrada.
     * @param threshold Limiar para binarização (-1 para desativar e usar gradiente contínuo).
     * @param invert    Se true, inverte as cores (fundo branco, bordas pretas).
     */
    private static void applySobelInternal(Bitmap bmp, int threshold, boolean invert) {

        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int[] pixels = new int[w * h];
        bmp.getPixels(pixels, 0, w, 0, 0, w, h);

        int[] outPixels = new int[w * h];

        // Kernels de Sobel para detecção horizontal (Gx) e vertical (Gy)
        int[][] gX = {{-1, 0, 1}, {-2, 0, 2}, {-1, 0, 1}};
        int[][] gY = {{-1, -2, -1}, {0, 0, 0}, {1, 2, 1}};

        for (int x = 0; x < w; x++) {
            for (int y = 1; y < h - 1; y++) {
                int s1 = 0;
                int s2 = 0;

                // Convolução 3x3
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        int px = x + dx;
                        int py = y + dy;

                        int r = 0;
                        if (px >= 0 && px < w && py >= 0 && py < h) {
                            int c = pixels[py * w + px];
                            r = (c >> 16) & 0xFF; // Usa apenas canal R (assumindo imagem grayscale)
                        }

                        s1 += gX[dx + 1][dy + 1] * r;
                        s2 += gY[dx + 1][dy + 1] * r;
                    }
                }

                // Magnitude do vetor gradiente
                double mag = Math.sqrt(s1 * s1 + s2 * s2);
                int val = (int) mag;

                if (threshold != -1) {
                    if (val >= threshold) val = 255;
                    else val = 0;
                } else {
                    if (val > 255) val = 255;
                    if (val < 0) val = 0;
                }

                if (invert) {
                    val = 255 - val;
                }

                int alpha = pixels[y * w + x] & 0xFF000000;
                outPixels[y * w + x] = alpha | (val << 16) | (val << 8) | val;
            }
        }
        bmp.setPixels(outPixels, 0, w, 0, 0, w, h);
    }

    /**
     * Aplica um desfoque Gaussiano (Gaussian Blur) através de convolução matricial.
     * <p>
     * Utiliza um kernel 5x5 com Sigma=2.0. Esta operação é bastante custosa ):
     * </p>
     *
     * @param bmp Bitmap de entrada.
     */
    private static void applyGaussianBlur(Bitmap bmp) {
        int kernelSize = 5;
        double sigma = 2.0;

        double[][] kernel = gaussianKernel(kernelSize, sigma);
        int kernelOffset = kernelSize / 2;

        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int[] pixels = new int[w * h];
        bmp.getPixels(pixels, 0, w, 0, 0, w, h);
        int[] outPixels = new int[w * h];

        for (int x = 0; x < w; x++) {
            for (int y = 0; y < h; y++) {
                double rSum = 0, gSum = 0, bSum = 0;

                for (int kx = 0; kx < kernelSize; kx++) {
                    for (int ky = 0; ky < kernelSize; ky++) {
                        int px = x + kx - kernelOffset;
                        int py = y + ky - kernelOffset;

                        if (px >= 0 && px < w && py >= 0 && py < h) {
                            int c = pixels[py * w + px];
                            int r = (c >> 16) & 0xFF;
                            int g = (c >> 8) & 0xFF;
                            int b = c & 0xFF;

                            double kVal = kernel[kx][ky];
                            rSum += r * kVal;
                            gSum += g * kVal;
                            bSum += b * kVal;
                        }
                    }
                }

                int finalR = (int) rSum;
                int finalG = (int) gSum;
                int finalB = (int) bSum;

                if (finalR > 255) finalR = 255;
                if (finalG > 255) finalG = 255;
                if (finalB > 255) finalB = 255;

                outPixels[y * w + x] = 0xFF000000 | (finalR << 16) | (finalG << 8) | finalB;
            }
        }
        bmp.setPixels(outPixels, 0, w, 0, 0, w, h);
    }

    /**
     * Gera uma matriz de kernel Gaussiano normalizada.
     *
     * @param dimension Dimensão da matriz (ex: 5 para kernel 5x5).
     * @param sigma     Desvio padrão da distribuição Gaussiana.
     * @return Matriz double[dim][dim] com a soma dos elementos igual a 1.0.
     */
    private static double[][] gaussianKernel(int dimension, double sigma) {
        double[][] k = new double[dimension][dimension];
        double sum = 0.0;
        int kernelOffset = dimension / 2;

        for (int x = 0; x < dimension; x++) {
            for (int y = 0; y < dimension; y++) {
                k[x][y] = gaussianXY(x - kernelOffset, y - kernelOffset, sigma);
                sum += k[x][y];
            }
        }
        for (int x = 0; x < dimension; x++) {
            for (int y = 0; y < dimension; y++) {
                k[x][y] /= sum;
            }
        }
        return k;
    }

    /**
     * Função de densidade de probabilidade Gaussiana 2D.
     */
    private static double gaussianXY(int x, int y, double sigma) {
        return (1.0 / (2 * Math.PI * sigma * sigma)) * Math.exp(-(x * x + y * y) / (2 * sigma * sigma));
    }
}
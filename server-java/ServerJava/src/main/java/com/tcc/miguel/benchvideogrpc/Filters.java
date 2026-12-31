package com.tcc.miguel.benchvideogrpc;

import java.util.Arrays;

public class Filters {


    /**
     * Filtro Grayscale (Escala de Cinza)
     */
    public static byte[] applyGrayscale(byte[] data, int width, int height) {
        byte[] output = Arrays.copyOf(data, data.length);

        for (int i = 0; i < output.length; i += 4) {
            int r = output[i] & 0xFF;
            int g = output[i + 1] & 0xFF;
            int b = output[i + 2] & 0xFF;

            int gray = (int) (0.299 * r + 0.587 * g + 0.114 * b);
            byte val = (byte) gray;

            output[i] = val;     // R
            output[i + 1] = val; // G
            output[i + 2] = val; // B
        }
        return output;
    }

    public static byte[] applyGaussianBlur(byte[] data, int width, int height, int kernelSize, double sigma) {

        int radius = kernelSize / 2;
        if (radius < 1) return Arrays.copyOf(data, data.length);

        double[] kernel = new double[kernelSize];
        double sum = 0;
        for (int i = 0; i < kernelSize; i++) {
            int x = i - radius;
            kernel[i] = Math.exp(-(x * x) / (2 * sigma * sigma));
            sum += kernel[i];
        }

        for (int i = 0; i < kernelSize; i++) kernel[i] /= sum;

        byte[] temp = new byte[data.length];
        byte[] output = new byte[data.length];

        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                double r = 0, g = 0, b = 0;
                for (int k = -radius; k <= radius; k++) {
                    int px = clampIndex(x + k, width);
                    int pos = (y * width + px) * 4;

                    double weight = kernel[k + radius];
                    r += (data[pos] & 0xFF) * weight;
                    g += (data[pos + 1] & 0xFF) * weight;
                    b += (data[pos + 2] & 0xFF) * weight;
                }
                int pos = (y * width + x) * 4;
                temp[pos] = (byte) r;
                temp[pos+1] = (byte) g;
                temp[pos+2] = (byte) b;
                temp[pos+3] = data[pos+3];
            }
        }

        for (int x = 0; x < width; x++) {
            for (int y = 0; y < height; y++) {
                double r = 0, g = 0, b = 0;
                for (int k = -radius; k <= radius; k++) {
                    int py = clampIndex(y + k, height);
                    int pos = (py * width + x) * 4;

                    double weight = kernel[k + radius];
                    r += (temp[pos] & 0xFF) * weight;
                    g += (temp[pos + 1] & 0xFF) * weight;
                    b += (temp[pos + 2] & 0xFF) * weight;
                }
                int pos = (y * width + x) * 4;
                output[pos] = (byte) r;
                output[pos+1] = (byte) g;
                output[pos+2] = (byte) b;
                output[pos+3] = temp[pos+3];
            }
        }
        return output;
    }


    public static byte[] applyPencil(byte[] data, int width, int height, int blurFactor) {

        byte[] gray = applyGrayscale(data, width, height);

        byte[] inverted = new byte[gray.length];

        for (int i = 0; i < gray.length; i+=4) {
            inverted[i] = (byte) (255 - (gray[i] & 0xFF));
            inverted[i+1] = (byte) (255 - (gray[i+1] & 0xFF));
            inverted[i+2] = (byte) (255 - (gray[i+2] & 0xFF));
            inverted[i+3] = gray[i+3];
        }

        int kSize = blurFactor % 2 == 0 ? blurFactor + 1 : blurFactor; // Deve ser ímpar
        byte[] blurred = applyGaussianBlur(inverted, width, height, kSize, kSize / 3.0);


        byte[] output = new byte[data.length];
        for (int i = 0; i < data.length; i+=4) {
            int base = gray[i] & 0xFF;
            int blend = blurred[i] & 0xFF;


            int result = 0;
            if (blend == 255) {
                result = 255;
            } else {
                result = Math.min(255, (base * 255) / (255 - blend));
            }

            output[i] = (byte) result;
            output[i+1] = (byte) result;
            output[i+2] = (byte) result;
            output[i+3] = gray[i+3];
        }
        return output;
    }

    private static int clampIndex(int val, int max) {
        if (val < 0) return 0;
        if (val >= max) return max - 1;
        return val;
    }
}
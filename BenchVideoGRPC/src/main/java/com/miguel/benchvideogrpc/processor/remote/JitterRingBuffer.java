package com.miguel.benchvideogrpc.processor.remote;

public class JitterRingBuffer {

    private final byte[][] buffer;
    private final int[] frameIndices;
    private final int capacity;

    public JitterRingBuffer(int capacity) {
        this.capacity = capacity;
        this.buffer = new byte[capacity][];
        this.frameIndices = new int[capacity];

        // Inicializa o array de índices com -1 para indicar que estão vazios
        for (int i = 0; i < capacity; i++) {
            frameIndices[i] = -1;
        }
    }

    /**
     * Insere um frame na posição correta do círculo.
     */
    public void put(int frameIndex, byte[] data) {
        int pos = frameIndex % capacity;

        // Guarda os dados e registra qual é o número real do frame que está ali
        buffer[pos] = data;
        frameIndices[pos] = frameIndex;
    }

    /**
     * Tenta pegar o frame esperado.
     * Retorna os bytes se ele estiver na janela, ou null se ainda não chegou.
     */
    public byte[] takeIfAvailable(int expectedFrameIndex) {
        int pos = expectedFrameIndex % capacity;

        // Verifica se a posição atual do círculo realmente pertence ao frame que queremos
        if (frameIndices[pos] == expectedFrameIndex && buffer[pos] != null) {
            byte[] data = buffer[pos];

            // RECICLAGEM: Zera a posição para liberar memória RAM e evitar clones fantasmas
            buffer[pos] = null;
            frameIndices[pos] = -1;

            return data;
        }

        return null; // O frame esperado ainda não chegou da rede
    }
}

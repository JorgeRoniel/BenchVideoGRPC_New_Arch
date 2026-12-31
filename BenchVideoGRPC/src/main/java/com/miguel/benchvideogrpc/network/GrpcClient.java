package com.miguel.benchvideogrpc.network;

import android.util.Log;
import com.google.protobuf.ByteString;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.stub.StreamObserver;
import videofilter.BenchVideoGrpc;
import videofilter.VideoFilterGrpc;

/**
 * <b>Cliente de Rede gRPC.</b>
 * <p>
 * Esta classe atua como a camada de abstração de rede, isolando a lógica de transporte
 * e serialização (Protocol Buffers) do restante da aplicação. É responsável por gerenciar
 * o ciclo de vida do {@link ManagedChannel} e orquestrar o envio de streams de dados.
 * </p>
 *
 *
 *
 * <p>
 * <b>Funcionalidades:</b>
 * <ul>
 * <li>Estabelecimento de conexão (Canal) com negociação de tamanho máximo de mensagem.</li>
 * <li>Criação de <i>Stubs</i> assíncronos para chamadas RPC.</li>
 * <li>Encapsulamento de dados binários (byte[]) em objetos Protobuf ({@link BenchVideoGrpc.VideoChunk}).</li>
 * </ul>
 * </p>
 *
 * @author Miguel (BenchVideoGRPC)
 * @version 1.0
 * @since 2025-01
 */
public class GrpcClient {

    private static final String TAG = "GrpcClient";

    private ManagedChannel channel;
    private VideoFilterGrpc.VideoFilterStub stub;
    private StreamObserver<BenchVideoGrpc.VideoChunk> requestObserver;

    /**
     * Estabelece a conexão com o servidor remoto.
     * <p>
     * Configura um canal <i>plaintext</i> (sem criptografia TLS, adequado para benchmarks em rede local)
     * e define os limites de tamanho de mensagem para suportar imagens de alta resolução.
     * </p>
     *
     * @param host       Endereço IP ou hostname do servidor.
     * @param port       Porta do serviço (ex: 50051).
     * @param maxMsgSize Tamanho máximo permitido para mensagens de entrada em bytes.
     */
    public void connect(String host, int port, int maxMsgSize) {
        channel = ManagedChannelBuilder.forAddress(host, port)
                .usePlaintext()
                .maxInboundMessageSize(maxMsgSize)
                .build();
        stub = VideoFilterGrpc.newStub(channel);
    }

    /**
     * Inicia o fluxo de streaming bidirecional.
     * <p>
     * Vincula o observador de resposta (quem receberá os dados do servidor) ao stub,
     * abrindo o stream de requisição para envio de dados.
     * </p>
     *
     * @param responseObserver O {@link StreamObserver} que processará as respostas vindas do servidor.
     */
    public void startStream(StreamObserver<BenchVideoGrpc.ProcessedChunk> responseObserver) {
        this.requestObserver = stub.process(responseObserver);
    }

    /**
     * Serializa e envia um frame de vídeo para o servidor.
     * <p>
     * Este metodo constrói o objeto Protobuf {@code VideoChunk}, definindo os metadados
     * necessários (índice, dimensões, filtro) e o payload de dados.
     * </p>
     *
     * @param data       Array de bytes contendo a imagem (JPEG).
     * @param filter     Enum do tipo de filtro a ser aplicado.
     * @param frameIndex Índice sequencial do frame no vídeo original.
     * @param width      Largura da imagem em pixels.
     * @param height     Altura da imagem em pixels.
     * @throws RuntimeException Se houver erro na camada de transporte gRPC.
     */
    public void sendFrame(byte[] data, BenchVideoGrpc.FilterType filter, int frameIndex, int width, int height) {
        try {
            BenchVideoGrpc.VideoChunk chunk = BenchVideoGrpc.VideoChunk.newBuilder()
                    .setData(ByteString.copyFrom(data))
                    .setFmt("JPEG")
                    .setFilter(filter)
                    .setFrameIndex(frameIndex)
                    .setLargura(width)
                    .setAltura(height)
                    .build();
            requestObserver.onNext(chunk);
        } catch (Exception e) {
            Log.e(TAG, "Erro crítico ao enviar frame via gRPC", e);
            throw e;
        }
    }

    /**
     * Envia um pacote de metadados de configuração.
     * <p>
     * Utiliza um frame com índice negativo (-1) e payload vazio para informar ao servidor
     * as dimensões e o filtro que serão utilizados na sessão, permitindo alocação prévia de recursos.
     * </p>
     *
     * @param filter Tipo de filtro selecionado.
     * @param width  Largura do vídeo.
     * @param height Altura do vídeo.
     */
    public void sendMetadata(BenchVideoGrpc.FilterType filter, int width, int height) {
        sendFrame(new byte[0], filter, -1, width, height);
    }

    /**
     * Sinaliza o fim do envio de dados pelo cliente.
     * <p>
     * Invoca {@code onCompleted()} no observer de requisição, informando ao servidor
     * que não haverá mais frames nesta sessão (Half-Close).
     * </p>
     */
    public void completeStream() {
        if (requestObserver != null) {
            requestObserver.onCompleted();
        }
    }

    /**
     * Encerra a conexão e libera recursos do canal.
     * <p>
     * Deve ser chamado ao destruir a Activity ou finalizar o benchmark para evitar
     * vazamento de conexões TCP.
     * </p>
     */
    public void shutdown() {
        if (channel != null && !channel.isShutdown()) {
            channel.shutdownNow();
        }
    }
}
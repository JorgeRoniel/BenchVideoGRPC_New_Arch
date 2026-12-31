package com.miguel.benchvideogrpc.processor.remote;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * <b>Contexto de Estado do Pipeline Remoto.</b>
 * <p>
 * Esta classe atua como um objeto de transferência de dados (DTO) mutável
 * projetado para encapsular o estado atual da execução do benchmark. Ela permite o compartilhamento
 * seguro de métricas e contadores entre a thread de envio (UI/Main), a thread de recebimento (gRPC Observer)
 * e o loop de processamento.
 * </p>
 * <p>
 * <b>Funcionalidades:</b>
 * <ul>
 * <li>Monitoramento de progresso (Enviados vs Recebidos).</li>
 * <li>Controle de sequência temporal para gravação de vídeo.</li>
 * <li>Armazenamento de métricas de latência do servidor.</li>
 * </ul>
 * </p>
 *
 * @author Miguel (BenchVideoGRPC)
 * @version 1.0
 * @since 2025-01
 */
public class PipelineContext {

    /**
     * Número total estimado de frames no vídeo.
     * Utilizado como denominador para o cálculo da porcentagem de progresso na UI.
     */
    public final long totalFrames;

    /**
     * Contador atômico de quadros enviados ao servidor via gRPC.
     * Representa a carga de trabalho já despachada.
     */
    public final AtomicInteger framesEnviados = new AtomicInteger(0);

    /**
     * Contador atômico de quadros processados e recebidos com sucesso.
     * Representa a carga de trabalho concluída e persistida localmente.
     */
    public final AtomicInteger framesRecebidos = new AtomicInteger(0);

    /**
     * Sequenciador lógico para geração de Timestamps de Apresentação
     * <p>
     * Garante que os frames sejam gravados no arquivo de saída com espaçamento temporal
     * correto.
     * </p>
     */
    public final AtomicInteger sequenciaGravacao = new AtomicInteger(0);


    /**
     * Timestamp (System.currentTimeMillis) da última vez que a UI foi notificada.
     * Usado para limitar a frequência de chamadas de callback (Throttling) e evitar travamentos da UI.
     */
    public long ultimaAtualizacaoUi = 0;

    /**
     * Inicializa o contexto com a estimativa de trabalho total.
     *
     * @param totalFrames Quantidade total de quadros prevista para o vídeo.
     */
    public PipelineContext(long totalFrames) {
        this.totalFrames = totalFrames;
    }
}
package com.miguel.benchvideogrpc.processor.local;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * <b>Contexto de Estado do Pipeline Local.</b>
 * <p>
 * Atua como um DTO  para armazenar
 * o progresso da execução do processamento de vídeo realizado localmente no dispositivo.
 * </p>
 * <p>
 * <b>Finalidade:</b>
 * Permitir que a thread de processamento compartilhe métricas de progresso
 * com a thread de interface (UI) de forma segura, sem condições de corrida.
 * </p>
 *
 * @author Miguel (BenchVideoGRPC)
 * @version 1.0
 * @since 2025-01
 */
public class LocalPipelineContext {

    /**
     * Estimativa do número total de quadros a serem processados.
     * Utilizado para calcular a porcentagem de conclusão na barra de progresso.
     */
    public final long totalFrames;

    /**
     * Contador atômico de quadros que completaram o ciclo (Decode -> Filter -> Encode).
     * Garante consistência mesmo se acessado por múltiplas threads de monitoramento.
     */
    public final AtomicInteger framesProcessados = new AtomicInteger(0);

    /**
     * Timestamp (System.currentTimeMillis) da última notificação enviada à UI.
     * Usado para implementar a lógica de <i>throttling</i> (limitação de frequência),
     * evitando que a atualização da interface consuma recursos excessivos da CPU.
     */
    public long ultimaAtualizacaoUi = 0;

    /**
     * Inicializa o contexto com a carga de trabalho total estimada.
     *
     * @param totalFrames Número total de quadros do vídeo.
     */
    public LocalPipelineContext(long totalFrames) {
        this.totalFrames = totalFrames;
    }
}
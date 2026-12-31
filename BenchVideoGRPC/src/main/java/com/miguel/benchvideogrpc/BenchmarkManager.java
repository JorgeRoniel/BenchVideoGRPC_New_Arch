package com.miguel.benchvideogrpc;

import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.miguel.benchvideogrpc.processor.interfaces.ProcessorCallback;
import com.miguel.benchvideogrpc.processor.interfaces.UiCallback;
import com.miguel.benchvideogrpc.processor.local.LocalProcessor;
import com.miguel.benchvideogrpc.processor.remote.RemoteProcessor;
import com.miguel.benchvideogrpc.utils.AssetUtils;
import com.miguel.benchvideogrpc.utils.CsvLogger;
import com.miguel.benchvideogrpc.utils.ResourceMonitor;

import java.io.File;
import java.io.IOException;
import java.time.LocalDateTime;
import java.util.Calendar;
import java.util.Locale;

import videofilter.BenchVideoGrpc;

/**
 * <b>Gerenciador Central de Benchmarking.</b>
 * <p>
 * Esta classe atua como o orquestrador (<i>Workflow Engine</i>) dos experimentos. É responsável
 * por automatizar a execução sequencial de múltiplas iterações de processamento de vídeo,
 * gerenciando tanto o cenário Local quanto o Remoto.
 * </p>
 * <p>
 * <b>Responsabilidades Principais:</b>
 * <ul>
 * <li><b>Controle de Ciclo de Vida:</b> Inicia, monitora e encerra sessões de teste.</li>
 * <li><b>Automação:</b> Executa <i>loops</i> de testes (ex: 30 iterações) sem intervenção do usuário.</li>
 * <li><b>Coleta de Dados:</b> Sincroniza o {@link ResourceMonitor} com o processamento para capturar métricas de hardware.</li>
 * <li><b>Persistência:</b> Agrega os dados de tempo, rede e energia e os envia para o {@link CsvLogger}.</li>
 * <li><b>Tratamento de Erros:</b> Garante que uma falha em uma iteração não interrompa a bateria de testes completa.</li>
 * </ul>
 * </p>
 *
 * @author Miguel (BenchVideoGRPC)
 * @version 1.0
 * @since 2025-01
 */
public class BenchmarkManager {

    private static final String TAG = "BenchmarkManager";

    private final Context context;
    private final LocalProcessor localProcessor = new LocalProcessor();
    private final RemoteProcessor remoteProcessor = new RemoteProcessor();
    private final ResourceMonitor monitor;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    // Estado da Execução
    private boolean isRunning = false;
    private int currentIteration = 0;
    private int totalIterations = 1;

    // Configuração da Sessão Atual
    private String currentHost;
    private int currentPort;
    private String currentVideoName;
    private String currentFilterName;
    private boolean isRemoteMode;
    private String currentSessionCsvName;
    private UiCallback uiCallback;
    private int queueCapacity;

    /**
     * Construtor padrão. Inicializa o monitor de recursos.
     *
     * @param context Contexto da aplicação para acesso a assets e sistema de arquivos.
     */
    public BenchmarkManager(Context context) {
        this.context = context;
        this.monitor = new ResourceMonitor(context);
    }

    /**
     * Inicia uma nova bateria de testes automatizada.
     * <p>
     * Configura o ambiente, define o nome do arquivo de log baseado nos parâmetros
     * e dispara a primeira iteração do loop de processamento.
     * </p>
     *
     * @param iterations Número total de repetições (iterações) a serem executadas.
     * @param videoName  Nome do arquivo de vídeo nos assets (ex: "video_teste.mp4").
     * @param filterName Nome do filtro a ser aplicado (ex: "Grayscale", "Pencil").
     * @param remote     Flag indicando se o processamento será via Offloading (true) ou Local (false).
     * @param host       Endereço do servidor gRPC (apenas modo remoto).
     * @param port       Porta do servidor gRPC (apenas modo remoto).
     * @param callback   Interface para atualização de progresso na UI.
     * @param queueCapacity Capacidade da fila bloqueante.
     */
    public void start(int iterations, String videoName, String filterName, boolean remote, String host, int port, int queueCapacity, UiCallback callback) {
        if (isRunning) return;

        this.isRunning = true;
        this.totalIterations = iterations;
        this.currentIteration = 1;
        this.currentVideoName = videoName;
        this.currentFilterName = filterName;
        this.isRemoteMode = remote;
        this.currentHost = host;
        this.currentPort = port;
        this.uiCallback = callback;
        this.queueCapacity = queueCapacity;

        String modeStr = remote ? "REMOTO" : "LOCAL";
        String vName = (videoName != null) ? videoName : "AutoDetect";
        this.currentSessionCsvName = String.format("bench_%s_%s_%s.csv", modeStr, filterName, vName);

        Log.d(TAG, "=== INICIANDO BENCHMARK (" + iterations + "x) ===");
        runNextIteration();
    }

    /**
     * Interrompe imediatamente a execução do benchmark.
     * <p>
     * Cancela iterações futuras pendentes no Handler, para os processadores (Local/Remoto)
     * e finaliza o monitoramento de recursos.
     * </p>
     */
    public void stop() {
        Log.d(TAG, "Parando Benchmark Manualmente.");
        isRunning = false;
        mainHandler.removeCallbacksAndMessages(null);
        try { monitor.stopMonitoring(); } catch (Exception e) {}
        localProcessor.stop();
        remoteProcessor.parar();
        if (uiCallback != null) uiCallback.onUpdate("Parado", "Cancelado pelo usuário.");
    }

    /**
     * Executa a lógica de uma única iteração de teste.
     * <p>
     * Este método implementa um padrão de recursão assíncrona (via {@code Handler.post}).
     * O fluxo de execução é:
     * <ol>
     * <li>Prepara arquivos de I/O.</li>
     * <li>Inicia o monitor de hardware.</li>
     * <li>Dispara o processador (Local ou Remoto).</li>
     * <li>No callback de conclusão, coleta estatísticas, salva no CSV e agenda a próxima iteração.</li>
     * </ol>
     * </p>
     */
    private void runNextIteration() {
        mainHandler.post(() -> {
            if (!isRunning) return;

            if (currentIteration > totalIterations) {
                finishBenchmark();
                return;
            }

            Log.d(TAG, "Iniciando Iteração: " + currentIteration + "/" + totalIterations);

            // Coleta de lixo forçada para reduzir ruído de memória entre iterações
            System.gc();

            File inputFile;
            File outputFile;

            try {
                if (currentVideoName == null || currentVideoName.isEmpty()) {
                    if (uiCallback != null) uiCallback.onUpdate("Preparando...", "Buscando asset...");
                    currentVideoName = AssetUtils.findFirstWebm(context);
                    if (currentVideoName == null) throw new IOException("Vídeo não encontrado nos assets.");

                    String modeStr = isRemoteMode ? "REMOTO" : "LOCAL";
                    this.currentSessionCsvName = String.format("bench_%s_%s_%s.csv", modeStr, currentFilterName, currentVideoName);
                }

                inputFile = AssetUtils.getFileFromAssets(context, currentVideoName);
                outputFile = new File(context.getFilesDir(), "processed_" + currentVideoName);

            } catch (Exception e) {
                Log.e(TAG, "Erro fatal de I/O na iteração " + currentIteration, e);
                stop();
                return;
            }

            BenchVideoGrpc.FilterType filterType = currentFilterName.equalsIgnoreCase("Pencil")
                    ? BenchVideoGrpc.FilterType.PENCIL
                    : BenchVideoGrpc.FilterType.GRAYSCALE;

            monitor.startMonitoring();
            long startTime = System.currentTimeMillis();

            ProcessorCallback internalCallback = new ProcessorCallback() {
                @Override
                public void onProgress(String status, String stats) {
                    if (!isRunning) return;
                    String title = String.format(Locale.getDefault(), "Iteração %d de %d", currentIteration, totalIterations);
                    if (uiCallback != null) uiCallback.onUpdate(title, status + "\n" + stats);
                }

                @Override
                public void onComplete(File result, int sent, int recv, long serverTimeMs) {
                    mainHandler.post(() -> {
                        if (!isRunning) return;

                        try {
                            long totalDurationMs = System.currentTimeMillis() - startTime;
                            ResourceMonitor.HardwareStats stats = monitor.stopMonitoring();
                            double netTime = isRemoteMode ? Math.max(0, totalDurationMs - serverTimeMs) : 0;

                            try {
                                salvarLogCsv(totalDurationMs / 1000.0, sent, recv, stats, false, serverTimeMs, netTime);
                            } catch (Exception e) {
                                Log.e(TAG, "Erro ao salvar CSV: " + e.getMessage());
                            }

                        } catch (Exception e) {
                            Log.e(TAG, "Erro genérico no onComplete: " + e.getMessage());
                        } finally {
                            agendarProxima();
                        }
                    });
                }

                @Override
                public void onError(String error) {
                    mainHandler.post(() -> {
                        if (!isRunning) return;
                        Log.e(TAG, "Erro na iteração " + currentIteration + ": " + error);

                        try {
                            ResourceMonitor.HardwareStats stats = monitor.stopMonitoring();
                            salvarLogCsv(-1, 0, 0, stats, true, 0, 0);
                        } catch (Exception e) {
                            Log.e(TAG, "Erro ao salvar log de erro: " + e.getMessage());
                        } finally {
                            if (uiCallback != null) uiCallback.onUpdate("Erro na #" + currentIteration, "Tentando próxima...");
                            agendarProxima();
                        }
                    });
                }
            };

            try {
                if (isRemoteMode) {
                    remoteProcessor.iniciar(context, inputFile, outputFile, currentHost, currentPort, filterType, internalCallback, queueCapacity);
                } else {
                    localProcessor.start(context, inputFile, outputFile, filterType, queueCapacity, internalCallback);
                }
            } catch (Exception e) {
                internalCallback.onError("Falha start: " + e.getMessage());
            }
        });
    }

    /**
     * Agenda a execução da próxima iteração com um atraso proposital.
     * <p>
     * O atraso (1.5s) serve para permitir o resfriamento térmico do dispositivo e
     * a estabilização das threads do sistema operacional.
     * </p>
     */
    private void agendarProxima() {
        currentIteration++;
        mainHandler.postDelayed(this::runNextIteration, 1500);
    }

    /**
     * Compila os dados da execução atual em um registro e solicita a persistência no CSV.
     */
    private void salvarLogCsv(double durationSec, int sent, int recv, ResourceMonitor.HardwareStats stats,
                              boolean isError, long serverTimeMs, double networkTimeMs) {
        CsvLogger logger = new CsvLogger();
        logger.iteration = currentIteration;

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            logger.timestamp = LocalDateTime.now().toString();
        } else {
            logger.timestamp = Calendar.getInstance().getTime().toString();
        }

        logger.durationSec = isError ? -1 : durationSec;
        logger.videoName = currentVideoName + (isError ? " (ERRO)" : "");
        logger.mode = isRemoteMode ? "REMOTO" : "LOCAL";
        logger.filter = currentFilterName;
        logger.framesSent = sent;
        logger.framesRecv = recv;
        logger.serverTimeMs = serverTimeMs;
        logger.networkTimeMs = networkTimeMs;
        logger.peakRamMb = stats.peakRamMb;
        logger.avgRamMb = stats.avgRamMb;
        logger.avgCurrentMa = stats.avgCurrentMa;
        logger.appCpuPct = stats.appCpuPct;
        logger.batteryLevel = stats.batteryLevel;
        logger.consumedMah = stats.consumedMah;

        logger.saveToCsv(context, this.currentSessionCsvName);
    }

    /**
     * Finaliza a sessão de benchmark e notifica a UI.
     */
    private void finishBenchmark() {
        Log.d(TAG, "Benchmark Finalizado.");
        isRunning = false;
        try { monitor.stopMonitoring(); } catch(Exception e){}
        if (uiCallback != null) uiCallback.onFinished("Benchmark de " + totalIterations + " iterações concluído!");
    }
}
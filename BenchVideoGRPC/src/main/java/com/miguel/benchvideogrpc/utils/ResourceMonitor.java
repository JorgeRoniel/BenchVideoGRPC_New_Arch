package com.miguel.benchvideogrpc.utils;

import android.app.ActivityManager;
import android.content.Context;
import android.os.BatteryManager;
import android.os.Debug;
import android.os.Process;

import static android.content.Context.ACTIVITY_SERVICE;

import java.util.Timer;
import java.util.TimerTask;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * <b>Monitor de Recursos de Hardware (Profiler).</b>
 * <p>
 * Esta classe é responsável pela instrumentação do dispositivo durante os testes.
 * Ela orquestra a coleta simultânea de métricas de Bateria, Memória RAM e CPU
 * através de uma estratégia de amostragem periódica (Sampling).
 * </p>
 * <p>
 * <b>Métricas Coletadas:</b>
 * <ul>
 * <li><b>Consumo Energético:</b> Corrente instantânea (mA) e capacidade acumulada (mAh).</li>
 * <li><b>Memória:</b> Pico e média de uso PSS (Proportional Set Size) em MB.</li>
 * <li><b>CPU:</b> Porcentagem média de utilização do processo em relação ao tempo de relógio.</li>
 * </ul>
 * </p>
 *
 * @author Miguel (BenchVideoGRPC)
 * @version 1.1
 * @since 2025-01
 */
public class ResourceMonitor {

    private final Context context;

    private Timer timer;
    private TimerTask samplingTask;

    private final AtomicBoolean isMonitoring = new AtomicBoolean(false);

    // Subsistemas de Coleta
    private final ColetorBateria coletorBateria;
    private final ColetorMemoria coletorMemoria;
    private final ColetorCPU coletorCPU;

    /**
     * Construtor padrão. Inicializa os coletores específicos para cada subsistema.
     *
     * @param context Contexto da aplicação para acesso aos serviços do sistema Android.
     */
    public ResourceMonitor(Context context) {
        this.context = context.getApplicationContext();
        this.coletorBateria = new ColetorBateria(this.context);
        this.coletorMemoria = new ColetorMemoria(this.context);
        this.coletorCPU = new ColetorCPU();
    }

    /**
     * Inicia a sessão de monitoramento.
     * <p>
     * Reinicia os contadores internos e ageda uma tarefa de amostragem (TimerTask)
     * para rodar a cada 200ms.
     * </p>
     */
    public synchronized void startMonitoring() {
        if (isMonitoring.get()) return;

        coletorBateria.reset();
        coletorMemoria.reset();
        coletorCPU.iniciar();

        isMonitoring.set(true);

        timer = new Timer("ResourceMonitorTimer", true);

        samplingTask = new TimerTask() {
            @Override
            public void run() {
                if (!isMonitoring.get()) return;
                // Executa a amostragem periódica (Polling)
                coletorBateria.amostrar();
                coletorMemoria.amostrar();
            }
        };

        // Agenda amostragem: Delay 0, Intervalo 200ms
        timer.scheduleAtFixedRate(samplingTask, 0, 200);
    }

    /**
     * Encerra a sessão de monitoramento e compila as estatísticas finais.
     * <p>
     * Interrompe o Timer, coleta os timestamps finais de CPU e calcula as médias
     * baseadas no tempo total de execução.
     * </p>
     *
     * @return Objeto {@link HardwareStats} contendo o resumo das métricas coletadas.
     */
    public synchronized HardwareStats stopMonitoring() {

        isMonitoring.set(false);

        if (samplingTask != null) {
            samplingTask.cancel();
            samplingTask = null;
        }

        if (timer != null) {
            timer.cancel();
            timer.purge();
            timer = null;
        }

        // Finaliza medição de CPU (Baseada em tempo total, não amostragem)
        coletorCPU.parar();

        HardwareStats stats = new HardwareStats();

        // Compila estatísticas de bateria baseadas na duração da CPU
        HardwareStats.BatteryStats batStats =
                coletorBateria.calcularEstatisticas(coletorCPU.getDuracaoTotalMs());

        stats.avgCurrentMa = batStats.avgCurrentMa;
        stats.consumedMah = batStats.consumedMah;
        stats.batteryLevel = batStats.level;

        stats.peakRamMb = coletorMemoria.getPicoEmMb();
        stats.avgRamMb = coletorMemoria.getMediaEmMb();
        stats.appCpuPct = coletorCPU.getUsoCpuPct();

        return stats;
    }

    /**
     * DTO (Data Transfer Object) para transporte das métricas finais consolidaddas.
     */
    public static class HardwareStats {
        /** Pico de uso de memória RAM em MB */
        public long peakRamMb;
        /** Média de uso de memória RAM em MB */
        public double avgRamMb;
        public double avgCurrentMa;
        public double consumedMah;
        public double appCpuPct;
        public int batteryLevel;

        static class BatteryStats {
            double avgCurrentMa;
            double consumedMah;
            int level;
        }
    }

    /**
     * Coletor especializado em métricas de energia via {@link BatteryManager}.
     */
    private static class ColetorBateria {

        private final BatteryManager batteryManager;
        private long sumCurrentMicroAmp = 0;
        private int sampleCount = 0;

        public ColetorBateria(Context context) {
            this.batteryManager =
                    (BatteryManager) context.getSystemService(Context.BATTERY_SERVICE);
        }

        public void reset() {
            sumCurrentMicroAmp = 0;
            sampleCount = 0;
        }

        /**
         * Captura a corrente instantânea (Instant Current).
         * A API retorna em microamperes (µA). O valor é acumulado para cálculo de média.
         */
        public void amostrar() {
            if (batteryManager == null) return;

            long currentNow =
                    batteryManager.getLongProperty(
                            BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);

            // Normaliza descarga (valores negativos) para positivo
            if (currentNow < 0) currentNow = Math.abs(currentNow);

            sumCurrentMicroAmp += currentNow;
            sampleCount++;
        }

        /**
         * Calcula a corrente média (mA) e o consumo total (mAh).
         *
         * @param duracaoMs Duração total do teste para cálculo de mAh.
         */
        public HardwareStats.BatteryStats calcularEstatisticas(long duracaoMs) {

            HardwareStats.BatteryStats stats = new HardwareStats.BatteryStats();

            if (batteryManager != null) {
                stats.level =
                        batteryManager.getIntProperty(
                                BatteryManager.BATTERY_PROPERTY_CAPACITY);
            } else {
                stats.level = -1;
            }

            if (sampleCount > 0 && duracaoMs > 0) {
                // Conversão µA -> mA (/1000) e cálculo da média aritmética
                stats.avgCurrentMa =
                        (sumCurrentMicroAmp / (double) sampleCount) / 1000.0;

                // Cálculo de Carga: Q = I * t (convertendo ms para horas)
                double durationHours = (duracaoMs / 1000.0) / 3600.0;
                stats.consumedMah = stats.avgCurrentMa * durationHours;
            } else {
                stats.avgCurrentMa = 0;
                stats.consumedMah = 0;
            }

            return stats;
        }
    }

    /**
     * Coletor especializado em métricas de memória via {@link ActivityManager}.
     * Foca no PSS (Proportional Set Size) para estimar o uso real de RAM do processo.
     */
    private static class ColetorMemoria {

        private final ActivityManager activityManager;
        private long peakRamPssKb = 0;
        private long sumPssKb = 0;
        private int sampleCount = 0;

        public ColetorMemoria(Context context) {
            this.activityManager =
                    (ActivityManager) context.getSystemService(ACTIVITY_SERVICE);
        }

        public void reset() {
            peakRamPssKb = 0;
            sumPssKb = 0;
            sampleCount = 0;
        }

        /**
         * Consulta o kernel para obter o uso de memória do processo atual.
         * Mantém o registro do pico (Peak Memory Usage) observado e acumula para média.
         */
        public void amostrar() {
            Debug.MemoryInfo[] memInfo =
                    activityManager.getProcessMemoryInfo(
                            new int[]{Process.myPid()});

            long currentPss = memInfo[0].getTotalPss();

            if (currentPss > peakRamPssKb) {
                peakRamPssKb = currentPss;
            }

            sumPssKb += currentPss;
            sampleCount++;
        }

        public long getPicoEmMb() {
            return peakRamPssKb / 1024;
        }

        /**
         * Calcula a média do uso de RAM observado durante as amostragens.
         * @return Média em MB.
         */
        public double getMediaEmMb() {
            if (sampleCount == 0) return 0;
            return (sumPssKb / (double) sampleCount) / 1024.0;
        }
    }

    /**
     * Coletor especializado em métricas de processamento via {@link Process}.
     * Calcula a utilização baseada na diferença entre tempo de CPU e tempo de relógio (Wall Clock).
     */
    private static class ColetorCPU {

        private long startCpuTime;
        private long startTimeWall;
        private long endCpuTime;
        private long endTimeWall;

        public void iniciar() {
            // Tempo gasto pelo processo em User+System space
            startCpuTime = Process.getElapsedCpuTime();
            startTimeWall = System.currentTimeMillis();
        }

        public void parar() {
            endCpuTime = Process.getElapsedCpuTime();
            endTimeWall = System.currentTimeMillis();
        }

        public long getDuracaoTotalMs() {
            return endTimeWall - startTimeWall;
        }

        /**
         * Calcula a porcentagem de uso da CPU.
         * Fórmula: (TempoCPU / TempoTotal) * 100
         */
        public double getUsoCpuPct() {
            long wallDelta = endTimeWall - startTimeWall;
            long cpuDelta = endCpuTime - startCpuTime;

            if (wallDelta > 0) {
                // Porcentagem bruta (pode passar de 100% em multicore)
                double cpu = (((double) cpuDelta / wallDelta) * 100.0);

                // Normaliza dividindo pelo número de núcleos lógicos disponíveis
                int numCores = Runtime.getRuntime().availableProcessors();
                double normalizedCpu = cpu / numCores;

                return normalizedCpu;
            }
            return 0.0;
        }
    }
}

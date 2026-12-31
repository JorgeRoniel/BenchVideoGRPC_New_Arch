package com.miguel.benchvideogrpc.utils;

import android.content.Context;
import android.os.Environment;
import android.util.Log;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.util.Locale;

/**
 * <b>Registrador de Métricas e Persistência em CSV.</b>
 * <p>
 * Esta classe atua como um Objeto de Transferência de Dados (DTO) especializado para o benchmark.
 * Sua responsabilidade primária é agregar todas as métricas coletadas durante uma iteração de teste
 * (tempo, recursos, rede) e persistí-las de forma estruturada em um arquivo CSV local.
 * </p>
 * <p>
 * <b>Funcionalidades:</b>
 * <ul>
 * <li>Normalização de unidades de tempo (ms para segundos) para análise estatística.</li>
 * <li>Sanitização de dados (ex: limite de teto para CPU).</li>
 * <li>Gerenciamento automático de cabeçalhos  para novos arquivos.</li>
 * <li>Formatação internacionalizada (Locale.US) para garantir compatibilidade com ferramentas de análise.</li>
 * </ul>
 * </p>
 *
 * @author Miguel (BenchVideoGRPC)
 * @version 1.0
 * @since 2025-01
 */
public class CsvLogger {

    public int iteration;
    public String timestamp;
    public double durationSec;
    public String mode;
    public String filter;
    public String videoName;
    public int framesSent;
    public int framesRecv;

    public long peakRamMb;
    public double avgRamMb;
    public int batteryLevel;
    public double avgCurrentMa;
    public double consumedMah;
    public double appCpuPct;

    public long serverTimeMs;
    public double networkTimeMs;

    /**
     * Persiste o estado atual do objeto em um arquivo CSV.
     * <p>
     * O método verifica a existência do arquivo alvo: se não existir, cria o arquivo e escreve
     * o cabeçalho padrão. Se existir, apenas anexa (append) a nova linha de dados.
     * </p>
     * <p>
     * <b>Nota sobre Formatação:</b> Utiliza {@link Locale#US} para garantir que separadores decimais
     * sejam pontos (.), evitando conflitos com o separador de colunas (vírgula) em softwares como Excel.
     * </p>
     *
     * @param context  Contexto do Android para acesso ao diretório de documentos externos/internos.
     * @param fileName Nome do arquivo de destino (ex: "resultados.csv").
     */
    public void saveToCsv(Context context, String fileName) {
        File dir = context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS);
        if (dir == null) dir = context.getFilesDir();
        File file = new File(dir, fileName);
        boolean isNew = !file.exists();

        try (FileWriter writer = new FileWriter(file, true)) {
            if (isNew) {
                writer.append("Iteracao,Timestamp,Modo,Filtro,Video,Tempo,Tempo_Servidor,Tempo_Rede,Frames_Env,Frames_Rec,RAM_Pico,RAM_Media,Bateria,Media_Corrente,Consumo,CPU\n");
            }

            double tempoServidorSeg = this.serverTimeMs / 1000.0;
            double tempoRedeSeg = this.networkTimeMs / 1000.0;
            double cpuLimitada = Math.min(this.appCpuPct, 100.0);

            writer.append(String.valueOf(this.iteration)).append(",")
                    .append(this.timestamp).append(",")
                    .append(this.mode).append(",")
                    .append(this.filter).append(",")
                    .append(this.videoName).append(",")
                    .append(String.format(Locale.US, "%.4f", this.durationSec)).append(",")
                    .append(String.format(Locale.US, "%.4f", tempoServidorSeg)).append(",")
                    .append(String.format(Locale.US, "%.4f", tempoRedeSeg)).append(",")
                    .append(String.valueOf(this.framesSent)).append(",")
                    .append(String.valueOf(this.framesRecv)).append(",")
                    .append(String.valueOf(this.peakRamMb)).append(",")
                    .append(String.format(Locale.US, "%.2f", this.avgRamMb)).append(",")
                    .append(String.valueOf(this.batteryLevel)).append(",")
                    .append(String.format(Locale.US, "%.2f", this.avgCurrentMa)).append(",")
                    .append(String.format(Locale.US, "%.6f", this.consumedMah)).append(",")
                    .append(String.format(Locale.US, "%.2f", cpuLimitada)).append("\n");

        } catch (IOException e) {
            Log.e("CSV", "Erro ao salvar log", e);
        }
    }
}

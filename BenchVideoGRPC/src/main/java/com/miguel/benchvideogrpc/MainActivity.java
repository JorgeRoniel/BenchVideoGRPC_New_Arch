package com.miguel.benchvideogrpc;

import android.media.MediaPlayer;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

import androidx.appcompat.app.AppCompatActivity;

import com.miguel.benchvideogrpc.processor.interfaces.UiCallback;
import com.miguel.benchvideogrpc.utils.AssetUtils;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * <b>Camada de Apresentação (UI) principal da aplicação de Benchmark.</b>
 * <p>
 * Esta Activity atua como o controlador frontal (<i>Front Controller</i>) para o sistema de testes,
 * orquestrando a interação do usuário com o {@link BenchmarkManager}.
 * </p>
 * <p>
 * <b>Responsabilidades:</b>
 * <ul>
 * <li><b>Configuração:</b> Permite a seleção de vídeos, filtros, modo de execução (Local/Remoto) e parâmetros de rede.</li>
 * <li><b>Feedback Visual:</b> Exibe progresso em tempo real, logs de execução e estado do sistema (Ocioso/Processando).</li>
 * <li><b>Validação:</b> Realiza a validação qualitativa dos resultados permitindo a reprodução comparativa ("Antes vs. Depois").</li>
 * </ul>
 * </p>
 * <p>
 * O ciclo de vida desta Activity está atrelado ao gerenciamento de recursos de energia (<i>WakeLock</i> implícito)
 * para garantir que testes de longa duração não sejam interrompidos pelo desligamento da tela.
 * </p>
 *
 * @author Miguel (BenchVideoGRPC)
 * @version 1.0
 * @since 2025-01
 */
public class MainActivity extends AppCompatActivity {

    private static final String TAG = "MainActivity";

    // --- Componentes de Interface
    private Spinner filterSpinner, videoSpinner;
    private RadioGroup rgProcessing;
    private RadioButton rbRemote;
    private EditText hostEditText;
    private TextView textStatus, textExec, labelVideoType;
    private ProgressBar progressBar;
    private VideoView videoViewMain;

    // Controles de Ação
    private Button btnExecute;        // Execução única
    private Button btnBenchmark;      // 50 testes
    private Button btnPlayProcessed;  // Reproduz resultado
    private Button btnPlayOriginal;   // Reproduz fonte (Input)
    private Button btnStop;           // Interrupção

    private BenchmarkManager benchmarkManager;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        //Isso aqui foi para a tela ficar ligada durante a execução, pois ocorria da tela desligar e a execução parar
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        benchmarkManager = new BenchmarkManager(this);

        initViews();
        setupListeners();
        loadAssetsList();
    }

    /**
     * Inicializa as referências aos componentes da View e configura os estados iniciais.
     */
    private void initViews() {
        filterSpinner = findViewById(R.id.filterSpinner);
        videoSpinner = findViewById(R.id.videoSpinner);
        rgProcessing = findViewById(R.id.rgProcessing);
        rbRemote = findViewById(R.id.rbRemote);
        hostEditText = findViewById(R.id.host_edit_text);
        textStatus = findViewById(R.id.text_status);
        textExec = findViewById(R.id.text_exec);
        labelVideoType = findViewById(R.id.labelVideoType);
        progressBar = findViewById(R.id.progressBar);
        videoViewMain = findViewById(R.id.videoViewMain);

        btnExecute = findViewById(R.id.button_execute);
        btnBenchmark = findViewById(R.id.button_benchmark);
        btnPlayOriginal = findViewById(R.id.btnPlayOriginal);
        btnPlayProcessed = findViewById(R.id.btnPlayProcessed);
        btnStop = findViewById(R.id.btnStop);

        String[] filters = {"Grayscale", "Pencil"};
        filterSpinner.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, filters));
    }

    /**
     * Define os Listeners para eventos de clique e alteração de estado.
     */
    private void setupListeners() {
        // Controle dinâmico da UI para o modo Remoto (Exibe campo de IP)
        rgProcessing.setOnCheckedChangeListener((g, id) ->
                hostEditText.setVisibility(id == R.id.rbRemote ? View.VISIBLE : View.GONE));


        btnExecute.setOnClickListener(v -> runProcess(1));
        btnBenchmark.setOnClickListener(v -> runProcess(50));

        // Botão de Parada
        btnStop.setOnClickListener(v -> {
            benchmarkManager.stop();
            textStatus.setText("Interrompido pelo Usuário");
            setUiBusy(false);
        });

        // Player: Carregar e tocar vídeo Original (Copia do Assets se necessário)
        btnPlayOriginal.setOnClickListener(v -> {
            if (videoSpinner.getSelectedItem() == null) return;
            String vidName = videoSpinner.getSelectedItem().toString();

            try {
                // Garante que o arquivo exista fisicamente no cache antes de tocar
                File f = AssetUtils.getFileFromAssets(this, vidName);
                playVideo(f, "Original: " + vidName);
            } catch (Exception e) {
                Log.e(TAG, "Erro ao carregar vídeo original dos assets", e);
                Toast.makeText(this, "Erro IO: " + e.getMessage(), Toast.LENGTH_SHORT).show();
            }
        });

        btnPlayProcessed.setOnClickListener(v -> {
            if (videoSpinner.getSelectedItem() == null) return;
            String vidName = videoSpinner.getSelectedItem().toString();

            File f = new File(getFilesDir(), "processed_" + vidName);

            if (f.exists() && f.length() > 0) {
                playVideo(f, "Processado (" + filterSpinner.getSelectedItem() + ")");
            } else {
                Toast.makeText(this, "Arquivo processado não encontrado. Execute o teste primeiro.", Toast.LENGTH_LONG).show();
            }
        });

        // Configura Player para Loop contínuo (útil para inspeção visual de artefatos)
        videoViewMain.setOnCompletionListener(MediaPlayer::start);
    }

    /**
     * Helper para configurar a fonte de mídia e iniciar a reprodução.
     *
     * @param file  Arquivo de vídeo local.
     * @param label Texto descritivo para exibir na UI.
     */
    private void playVideo(File file, String label) {
        labelVideoType.setText(label);
        videoViewMain.setVideoPath(file.getAbsolutePath());
        videoViewMain.start();
    }

    /**
     * Valida os inputs e inicia a sequência de execução através do {@link BenchmarkManager}.
     *
     * @param iterations Número de iterações do teste (1 para Debug, N para Benchmark Estatístico).
     */
    private void runProcess(int iterations) {
        if (videoSpinner.getSelectedItem() == null) {
            Toast.makeText(this, "Selecione um vídeo válido.", Toast.LENGTH_SHORT).show();
            return;
        }

        String video = videoSpinner.getSelectedItem().toString();
        String filter = filterSpinner.getSelectedItem().toString();
        boolean isRemote = rbRemote.isChecked();

        String host = "192.168.0.1";
        int port = 50051;

        if (isRemote) {
            String hostTxt = hostEditText.getText().toString();
            try {
                // Parser simples de IP:Porta
                String[] parts = hostTxt.split(":");
                host = parts[0];
                if (parts.length > 1) port = Integer.parseInt(parts[1]);
            } catch (Exception e) {
                Toast.makeText(this, "Formato de Endereço inválido (Use IP:Porta).", Toast.LENGTH_SHORT).show();
                return;
            }
        }

        // Bloqueia a UI para evitar condições de corrida
        setUiBusy(true);

        // Capacidade da fila bloqueante
        int queueCapacity = 10;
        benchmarkManager.start(iterations, video, filter, isRemote, host, port, queueCapacity, new UiCallback() {
            @Override
            public void onUpdate(String status, String details) {
                runOnUiThread(() -> {
                    textStatus.setText(status);
                    textExec.setText(details);
                });
            }

            @Override
            public void onFinished(String summary) {
                runOnUiThread(() -> {
                    setUiBusy(false); // Libera a UI
                    textStatus.setText("Ciclo Finalizado");
                    textExec.setText(summary);
                    Toast.makeText(MainActivity.this, "Execução concluída com sucesso.", Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    private String getAbsoluteVideoPath(String fileName){
        // 1. Remove espaços em branco acidentais (MUITO comum em Spinners!)
        fileName = fileName.trim();

        File cacheFile = new File(getCacheDir(), fileName);

        // 2. Se o arquivo existe, mas tem 0 bytes (corrompido de testes anteriores), nós o apagamos
        if (cacheFile.exists() && cacheFile.length() == 0) {
            Log.w("VideoExtractor", "Arquivo vazio encontrado no cache. Deletando...");
            cacheFile.delete();
        }

        // 3. Se não existe, fazemos a cópia do assets para o cache físico
        if (!cacheFile.exists()) {
            Log.d("VideoExtractor", "Iniciando extração do assets para: " + cacheFile.getAbsolutePath());

            try (InputStream is = getAssets().open(fileName);
                 FileOutputStream fos = new FileOutputStream(cacheFile)) {

                byte[] buffer = new byte[8192]; // Buffer de 8KB (bem mais rápido para vídeos)
                int length;
                int totalBytes = 0;

                while ((length = is.read(buffer)) > 0) {
                    fos.write(buffer, 0, length);
                    totalBytes += length;
                }
                Log.d("VideoExtractor", "Cópia concluída com sucesso! Tamanho: " + (totalBytes / 1024) + " KB");

            } catch (IOException e) {
                Log.e("VideoExtractor", "Falha absurda ao copiar o vídeo: " + e.getMessage());
                e.printStackTrace();
                return null; // Cancela a operação
            }
        } else {
            Log.d("VideoExtractor", "Vídeo já estava pronto no cache. Tamanho: " + (cacheFile.length() / 1024) + " KB");
        }

        // Retorna o caminho absoluto e real que o C++ precisa
        return cacheFile.getAbsolutePath();
    }

    /**
     * Gerencia o estado de habilitação dos componentes de UI.
     * <p>
     * Evita que o usuário inicie múltiplos processos concorrentes ou altere configurações
     * durante uma execução crítica.
     * </p>
     *
     * @param busy {@code true} se o sistema estiver ocupado processando.
     */
    private void setUiBusy(boolean busy) {
        progressBar.setVisibility(busy ? View.VISIBLE : View.GONE);

        // Desabilita controles de entrada
        btnExecute.setEnabled(!busy);
        btnBenchmark.setEnabled(!busy);
        btnPlayOriginal.setEnabled(!busy);
        btnPlayProcessed.setEnabled(!busy);
        filterSpinner.setEnabled(!busy);
        videoSpinner.setEnabled(!busy);

        // Habilita apenas o botão de Parada
        btnStop.setEnabled(busy);
        btnStop.setAlpha(busy ? 1.0f : 0.5f);
    }

    /**
     * Varre a pasta 'assets' do APK em busca de arquivos de vídeo suportados (.mp4, .webm).
     */
    private void loadAssetsList() {
        List<String> videoFiles = new ArrayList<>();
        try {
            String[] files = getAssets().list("");
            if (files != null) {
                for (String f : files) {
                    if (f.toLowerCase().endsWith(".webm") || f.toLowerCase().endsWith(".mp4")) {
                        videoFiles.add(f);
                    }
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Falha crítica ao listar assets", e);
        }

        if (videoFiles.isEmpty()) {
            videoFiles.add("Nenhum vídeo encontrado nos Assets");
            btnExecute.setEnabled(false);
            btnBenchmark.setEnabled(false);
        }
        videoSpinner.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, videoFiles));
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        // Garante que nenhum processamento fique órfão ao fechar o app
        if (benchmarkManager != null) benchmarkManager.stop();
    }
}
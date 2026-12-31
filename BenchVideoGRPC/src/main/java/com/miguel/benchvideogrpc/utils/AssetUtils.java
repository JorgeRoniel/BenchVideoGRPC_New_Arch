package com.miguel.benchvideogrpc.utils;

import android.content.Context;
import android.util.Log;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Utilitário responsável pela gestão e extração de recursos estáticos (assets) da aplicação.
 * <p>
 * Esta classe facilita a interoperabilidade entre o sistema de arquivos comprimido do APK (read-only)
 * e o armazenamento interno do dispositivo, permitindo que APIs que exigem descritores de arquivo reais,
 * como {@link android.media.MediaExtractor}, acessem os recursos de mídia.
 * </p>
 */
public class AssetUtils {

    private static final String TAG = "AssetUtils";

    /**
     * Realiza uma varredura no diretório raiz de assets em busca do primeiro arquivo de vídeo
     * compatível com o formato WebM.
     *
     * @param context Contexto da aplicação necessário para acessar o {@link android.content.res.AssetManager}.
     * @return O nome do arquivo (filename) do primeiro vídeo .webm encontrado ou {@code null} caso inexistente.
     * @throws IOException Se ocorrer uma falha de I/O ao listar o conteúdo do diretório.
     */
    public static String findFirstWebm(Context context) throws IOException {
        String[] files = context.getAssets().list("");

        if (files != null) {
            for (String filename : files) {
                if (filename.toLowerCase().endsWith(".webm")) {
                    Log.d(TAG, "Recurso de vídeo identificado: " + filename);
                    return filename;
                }
            }
        }
        return null;
    }

    /**
     * Transfere um arquivo do diretório de assets para o armazenamento interno da aplicação.
     * <p>
     * Implementa uma estratégia de persistência idempotente: verifica a existência e integridade
     * do arquivo no destino antes de iniciar a operação de cópia, minimizando overhead de I/O
     * em execuções subsequentes.
     * </p>
     *
     * @param context Contexto para acesso aos diretórios de arquivos internos e assets.
     * @param assetFileName Nome do arquivo de origem localizado na raiz dos assets.
     * @return Uma instância de {@link File} apontando para o recurso acessível no armazenamento interno.
     * @throws IOException Se houver falha na transferência dos streams de dados.
     */
    public static File getFileFromAssets(Context context, String assetFileName) throws IOException {
        File outFile = new File(context.getFilesDir(), assetFileName);

        if (outFile.exists() && outFile.length() > 0) {
            return outFile;
        }

        try (InputStream in = context.getAssets().open(assetFileName);
             OutputStream out = new FileOutputStream(outFile)) {

            byte[] buffer = new byte[4096];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
            out.flush();
        }
        return outFile;
    }
}
package com.miguel.benchvideogrpc.processor.interfaces;

import java.io.File;

public interface ProcessorCallback {
    void onProgress(String statusText, String statsText);
    void onComplete(File result, int sentFrames, int receivedFrames, long serverTimeMs);
    void onError(String error);
}
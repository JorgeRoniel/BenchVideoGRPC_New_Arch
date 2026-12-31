package com.miguel.benchvideogrpc.processor.interfaces;

public interface UiCallback {
    void onUpdate(String status, String details);
    void onFinished(String resultSummary);
}

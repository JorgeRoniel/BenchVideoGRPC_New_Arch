package com.miguel.benchvideogrpc.processor.local;

import android.graphics.Bitmap;
import com.miguel.benchvideogrpc.utils.FilterUtils;
import videofilter.BenchVideoGrpc;

public class LocalFilterService {
    public void apply(Bitmap bmp, BenchVideoGrpc.FilterType filterType) {
        if (filterType == BenchVideoGrpc.FilterType.PENCIL) {
            FilterUtils.applyPencil(bmp);
        } else {
            FilterUtils.applyAverageGrayScale(bmp);
        }
    }
}
package com.upvideo.app

import android.content.res.AssetManager
import android.graphics.Bitmap

object Upscaler {
    init {
        System.loadLibrary("upscaler")
    }

    external fun load(assets: AssetManager, param: String, bin: String, scale: Int): Int
    external fun process(input: Bitmap, output: Bitmap): Int
}

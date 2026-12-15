package com.homelai

object NativeLlm {
    init { System.loadLibrary("homelai") }
    external fun generate(modelPath: String, prompt: String, maxTokens: Int): String
}

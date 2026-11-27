package com.tftass.app.bridge

/**
 * Text behind the "Sao chép cho Claude Code" button. Self-contained: pasted into Claude Code it
 * downloads the client and explains how to use it. Read by Claude Code, therefore English.
 */
object ClaudeSetup {
    const val REPO = "zenoue/tft_ass"
    const val SCRIPT_BRANCH = "main"
    const val SCRIPT_PATH = "~/.tftbridge/tft_bridge.py"

    fun scriptUrl() = "https://raw.githubusercontent.com/$REPO/$SCRIPT_BRANCH/tools/tft_bridge.py"

    fun block(bridgeId: String, password: String, tunnelUrl: String?): String {
        val run = "python3 $SCRIPT_PATH"
        return buildString {
            append("# TFT assistant on my Android phone (https://github.com/$REPO): live TFT board state\n")
            append("# recognised on the phone by a small local model (board 4x7 hexes + 9 bench slots).\n")
            append("mkdir -p ~/.tftbridge && curl -fsSL ${scriptUrl()} -o $SCRIPT_PATH\n")
            append("export TFT_BRIDGE_ID='$bridgeId'\n")
            append("export TFT_BRIDGE_PASSWORD='$password'\n")
            if (tunnelUrl != null) append("export TFT_BRIDGE_URL='$tunnelUrl'\n")
            append("$run ping   # always ping first\n")
            append("#\n")
            append("# Usage (both env vars must be set in every shell that runs it):\n")
            append("#   $run state              # last recognised board (JSON: board[row,col,unit,stars,conf], bench[...])\n")
            append("#   $run scan               # capture the screen now and recognise\n")
            append("#   $run watch 5            # print the board whenever it changes, polling every 5 s\n")
            append("#   $run screenshot s.jpg   # current game screen (downscaled JPEG)\n")
            append("#   $run crops DIR          # slot crops for labelling / training the model\n")
            append("#   $run layout | calibrate layout.json | install-model URL SHA256 LABELS_URL LABELS_SHA256\n")
            append("#   $run --help\n")
            append("# Notes:\n")
            append("#   - The overlay must be on in the app (it owns the screen capture). \"no reachable tunnel\":\n")
            append("#     the bridge is off, or this network blocks ntfy.sh / *.lhr.life. The tunnel URL changes by\n")
            append("#     itself; the client finds the new one through TFT_BRIDGE_ID. Just retry.\n")
            append("#   - Errors exit 1: -2 wrong password, -5 clock skew > 5 min, -6 duplicate request,\n")
            append("#     -7 no screen capture (overlay off), -8 no model / not calibrated.\n")
            append("#   - Every command is shown to the phone's owner in the app.")
        }
    }
}

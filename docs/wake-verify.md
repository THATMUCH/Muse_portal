# Trained check for a wake phrase

Vosk stays the first stage. When **Voice and calls > Trained check** is on, a small TensorFlow Lite
model has to agree before a call opens. The check is **off by default**. With it off, a phrase of your
own behaves exactly as it does with Vosk alone. "Hey Muse" never uses this check.

A Vosk accept that the model does not confirm does not open a call. The log line is the score and the
threshold, or a short reason (`model-missing`, `model-incompatible`, `clip-missing`, `model-failed`).
It does not contain audio, and it does not contain any other words that were heard.

## Spike (9 December 2026)

Question: can a French phrase, « Dis Phobos », be trained and run on a Portal 10" (Android 10, arm64)
inside the current CPU budget?

**Not trained in this environment.** The machine used for the spike has Python 3.12, 4 CPUs and no GPU.
No Meta Portal was attached, so CPU on the device was not measured. No model file and no voice
recording were added to the repository.

What was checked:

| Question | Result |
|---|---|
| Home Assistant's guided trainer | English only. The [wake word page](https://www.home-assistant.io/voice_control/create_wake_word/) says: "Currently, only wake words in English are supported." It trains an openWakeWord model from Piper and takes about an hour on Colab. |
| openWakeWord itself | The project [says it only supports English](https://github.com/dscripka/openWakeWord), because the text-to-speech used for its training data is English. Its published wake-word files are [CC BY-NC-SA 4.0](https://creativecommons.org/licenses/by-nc-sa/4.0/), which cannot be shipped in this Apache-2.0 app. Code of the library is Apache 2.0. A classifier still needs the shared mel and embedding models; those published weights are not vendored here. |
| microWakeWord | The better tool for a French phrase. It trains an end-to-end model on spectrograms of whatever Piper speaks, including a French voice, and the result is a small int8 `.tflite` meant for a microcontroller. The project's own README says training is for advanced users and that the basic notebook will most likely **not** produce a usable model. Negative data is a large Hugging Face set. That run was not started here: no GPU, and a model that the authors already call unusable would not answer the Portal question. |
| French speech synthesis | Piper has French voices (`fr_FR-siwis-medium`, `fr_FR-upmc-medium`, `fr_FR-tom-medium`). They are the right source for clips. They were not downloaded in this spike. |
| Model size | Not measured, because no model was produced. A microWakeWord streaming model is typically a few hundred kilobytes. An openWakeWord classifier is small too, but only together with the mel and embedding models, which are several megabytes. |
| CPU on a Portal 10" | Not measured. Vosk already uses about a tenth of one core the whole time it listens. This check is not a second listener: it runs once, on one thread, on the short clip Vosk just accepted, with XNNPACK left off for the Portal's CPU. The cost has to be timed on the device with a real model. |
| Interpreter size | Measured in this build: `libtensorflowlite_jni.so` for arm64 is 3.4 MB uncompressed inside the release APK. It is linked even while the check is off, so the owner can turn the check on without another build. |

Personal recordings of an owner are out of scope for the repository, the same way Mike415 keeps a
personal model out of the tree. `third_party/` is gitignored, and so is every `*.tflite`.

## What the app will run

The interpreter is TensorFlow Lite (`org.tensorflow:tensorflow-lite:2.16.1`, Apache 2.0). It is the
runtime for a model the owner trains and does not commit. It is loaded only when the trained check is
on. The published openWakeWord and microWakeWord files are **not** this contract, so dropping one of
those in unchanged makes the check refuse the file and open no call:

- microWakeWord expects int8 spectrogram frames from the TensorFlow Lite Micro frontend (40 features,
  30 ms windows, every 10 ms) and then a streaming model. Copying that frontend without its test
  vectors would score the wrong features, so it is not included.
- openWakeWord is three models. Its published weights are non-commercial.

A file is accepted only when all of these hold:

- TensorFlow Lite schema 3 (the four bytes at offset 4 are `TFL3`)
- one float32 input, shape `[1, N]` or `[N]`, with `N` from 8000 to 64000 (0.5 s to 4 s at 16 kHz)
- samples are mono 16-bit PCM divided by 32768, so they lie in −1..1; the app centers the phrase clip in that window
- one float32 output; the first value is the probability, and only a value from 0 to 1 can confirm
- size from 1 byte to 20 MB

The default threshold is 0.50. The menu also offers 0.70 (strict) and 0.30 (sensitive). A score equal
to the threshold confirms.

## Train a French model

Do this on a machine you control. Do not commit the model or the clips.

1. Install TensorFlow and [Piper](https://github.com/rhasspy/piper). Download one French voice, for
   example `fr_FR-siwis-medium`, from the Piper voice list. Generate several thousand clips of the
   phrase only (`dis phobos`, and the pronunciations you actually use). Keep them outside this
   repository.
2. Generate negative clips: other French sentences, not the phrase. Use speech you have the right to
   train on. Do not put a person's real recordings into git. If you record yourself to tune the model,
   leave those files on that machine.
3. Train a small network whose **input is the raw PCM window** and whose **output is one sigmoid**.
   Keep every feature step inside the graph, so the exported file matches the contract above. A 1.5 s
   window is 24000 samples. Float32 is required; a quantized int8 file is refused.
4. Export:

```python
converter = tf.lite.TFLiteConverter.from_keras_model(model)
converter.optimizations = []  # stay float32
open("model.tflite", "wb").write(converter.convert())
```

5. Point the app at the file and rebuild:

```bash
./tools/prepare-wake-verify.sh /path/to/model.tflite
./gradlew :app:assembleRelease
```

6. Install, then **Voice and calls > Trained check**. The first log line is `wake verify: model ready`
   or `wake verify: model missing`. A missing or incompatible model does not open a call while the
   check is on.

`tools/prepare-wake-verify.sh` only copies a local file. It does not download one.

## Bench

The README figures are the Vosk-only measurement, before this check: 46 of 51 phrases heard, no false
wake in four minutes of ordinary speech, 11 false wakes in three minutes of sentences written to sound
like the phrase. Those numbers are the baseline in `WakeBench.published()`.

The same counts have to be taken again **on a Portal**, with the check off and then on, once a French
model exists. This environment cannot play that set into a Portal microphone, and it has no model to
score. `WakeBench.summary` prints both sides in one shape:

```
46 of 51 phrases heard, 0 false wakes in 4 minutes of ordinary speech, 11 in 3 minutes of similar phrases
```

What to record on the device:

- the same 51 phrases, detection count, and the delay after the last word
- false wakes during ordinary speech, with the duration
- false wakes during near phrases, with the duration
- `adb logcat -s PortalMuse` while doing it: `wake verify:` lines show a score, never audio
- one core's time, or the listening thread, with the check off and on, to see the extra CPU

## Logs

```
wake verify: model missing threshold 0.50
wake verify: “dis phobos” rejected model-missing
wake verify: “dis phobos” rejected score 0.12 threshold 0.50
wake verify: “dis phobos” confirmed score 0.91 threshold 0.50
```

`model-failed` is an error in the diagnostics panel. A low score is not: the check did its job.

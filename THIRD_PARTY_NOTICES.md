# Third party notices

The published app contains the following work of others, besides what [NOTICE](NOTICE) describes.

| Component | Licence |
|---|---|
| [muse-gadget-sdk](https://github.com/facebookincubator/muse-gadget-sdk), including the "Hey Muse" detector and model | Apache 2.0, Copyright (c) Meta Platforms, Inc. and affiliates |
| [ExecuTorch](https://github.com/pytorch/executorch) | BSD 3-Clause; text in `licenses.zip` of each release |
| [ESP-NN](https://github.com/espressif/esp-nn), [esp-micro-speech-features](https://github.com/esphome/esp-micro-speech-features) | Apache 2.0; texts in `licenses.zip` |
| [Vosk](https://github.com/alphacep/vosk-api) with [Kaldi](https://github.com/kaldi-asr/kaldi) and [OpenFst](https://www.openfst.org/) | Apache 2.0 |
| [Vosk French model](https://alphacephei.com/vosk/models) `vosk-model-small-fr-0.22` | Apache 2.0 |
| [Java Native Access](https://github.com/java-native-access/jna) | Apache 2.0 or LGPL 2.1, used here under Apache 2.0 |
| [TensorFlow Lite](https://www.tensorflow.org/lite) `org.tensorflow:tensorflow-lite:2.16.1` | Apache 2.0. Interpreter for an optional personal wake-phrase model. The model is not part of this repository. |
| [OkHttp and Okio](https://square.github.io/okhttp/), Square | Apache 2.0 |
| [Kotlin standard library](https://kotlinlang.org/), JetBrains | Apache 2.0 |
| [Material Icons](https://fonts.google.com/icons), Google | Apache 2.0 |
| [Bouncy Castle](https://www.bouncycastle.org/) | Bouncy Castle licence, below |

The Apache License 2.0 is in [LICENSE](LICENSE). The training data of the wake word model is credited in
[`ATTRIBUTION.md`](app/src/main/cpp/muse_wakeword/models/ATTRIBUTION.md).

## Bouncy Castle licence

Copyright (c) 2000-2024 The Legion of the Bouncy Castle Inc. (https://www.bouncycastle.org)

Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated
documentation files (the "Software"), to deal in the Software without restriction, including without limitation
the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and
to permit persons to whom the Software is furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all copies or substantial portions of
the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED
TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL
THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF
CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER
DEALINGS IN THE SOFTWARE.

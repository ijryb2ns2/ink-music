#import "SignalsmithBridge.h"
#include "signalsmith-stretch.h"
#include <algorithm>
#include <cmath>
#include <cstring>
#include <vector>

@implementation SignalsmithPitchNode {
    signalsmith::stretch::SignalsmithStretch<float> _stretch;
    double _sampleRate;
    int _channels;
    float _lastSemitones;
    std::vector<std::vector<float>> _inScratch;
    std::vector<std::vector<float>> _outScratch;
    std::vector<float *> _inPtrs;
    std::vector<float *> _outPtrs;
    static constexpr int kMaxFrames = 8192;
}

- (instancetype)initWithSampleRate:(double)sampleRate channels:(int)channels {
    self = [super init];
    if (self) {
        _sampleRate = sampleRate > 0.0 ? sampleRate : 44100.0;
        _channels = std::max(1, std::min(8, channels));
        _lastSemitones = 0.0f;
        _stretch.configure(_channels, 4096, 1024);
        _stretch.setTransposeSemitones(0.0f, static_cast<float>(8000.0 / _sampleRate));
        _inScratch.resize(_channels, std::vector<float>(kMaxFrames, 0.0f));
        _outScratch.resize(_channels, std::vector<float>(kMaxFrames, 0.0f));
        _inPtrs.resize(_channels);
        _outPtrs.resize(_channels);
        for (int c = 0; c < _channels; ++c) {
            _inPtrs[c] = _inScratch[c].data();
            _outPtrs[c] = _outScratch[c].data();
        }
        // Warm up internal STFT buffers once so CoreAudio's render callback never allocates
        _stretch.process(_inPtrs.data(), 4096, _outPtrs.data(), 4096);
        _stretch.reset();
    }
    return self;
}

- (double)latencyMs {
    int total = _stretch.inputLatency() + _stretch.outputLatency();
    return static_cast<double>(total) * 1000.0 / _sampleRate;
}

- (void)setSemitones:(float)semitones {
    if (std::fabs(semitones - _lastSemitones) > 0.001f) {
        _lastSemitones = semitones;
        _stretch.setTransposeSemitones(semitones, static_cast<float>(8000.0 / _sampleRate));
    }
}

- (void)reset {
    _stretch.reset();
    _lastSemitones = 0.0f;
    _stretch.setTransposeSemitones(0.0f, static_cast<float>(8000.0 / _sampleRate));
}

- (void)processNonInterleaved:(float * _Nullable const *)channels
                 channelCount:(int)channelCount
                       frames:(int)frames {
    int ch = std::min(_channels, channelCount);
    if (ch <= 0 || frames <= 0) return;
    int offset = 0;
    while (offset < frames) {
        int n = std::min(frames - offset, kMaxFrames);
        for (int c = 0; c < ch; ++c) {
            if (channels[c] != nullptr) {
                std::memcpy(_inScratch[c].data(), channels[c] + offset, static_cast<size_t>(n) * sizeof(float));
            } else {
                std::fill_n(_inScratch[c].data(), n, 0.0f);
            }
        }
        for (int c = ch; c < _channels; ++c) {
            std::fill_n(_inScratch[c].data(), n, 0.0f);
        }
        _stretch.process(_inPtrs.data(), n, _outPtrs.data(), n);
        for (int c = 0; c < ch; ++c) {
            if (channels[c] != nullptr) {
                std::memcpy(channels[c] + offset, _outScratch[c].data(), static_cast<size_t>(n) * sizeof(float));
            }
        }
        offset += n;
    }
}

- (void)processInterleaved:(float *)samples
              channelCount:(int)channelCount
                    frames:(int)frames {
    int ch = std::min(_channels, channelCount);
    if (ch <= 0 || frames <= 0) return;
    int offset = 0;
    while (offset < frames) {
        int n = std::min(frames - offset, kMaxFrames);
        for (int i = 0; i < n; ++i) {
            int base = (offset + i) * channelCount;
            for (int c = 0; c < ch; ++c) {
                _inScratch[c][i] = samples[base + c];
            }
        }
        for (int c = ch; c < _channels; ++c) {
            std::fill_n(_inScratch[c].data(), n, 0.0f);
        }
        _stretch.process(_inPtrs.data(), n, _outPtrs.data(), n);
        for (int i = 0; i < n; ++i) {
            int base = (offset + i) * channelCount;
            for (int c = 0; c < ch; ++c) {
                samples[base + c] = _outScratch[c][i];
            }
        }
        offset += n;
    }
}

@end

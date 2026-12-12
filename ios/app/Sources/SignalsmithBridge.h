#import <Foundation/Foundation.h>

NS_ASSUME_NONNULL_BEGIN

/// Real-time STFT polyphonic pitch-shifter wrapper around Signalsmith Stretch (MIT),
/// preallocated for lock-free / allocation-free use inside CoreAudio MTAudioProcessingTap.
@interface SignalsmithPitchNode : NSObject

- (instancetype)initWithSampleRate:(double)sampleRate channels:(int)channels;
- (double)latencyMs;
- (void)setSemitones:(float)semitones;
- (void)reset;
- (void)processNonInterleaved:(float * _Nullable const * _Nonnull)channels
                 channelCount:(int)channelCount
                       frames:(int)frames;
- (void)processInterleaved:(float *)samples
              channelCount:(int)channelCount
                    frames:(int)frames;

@end

NS_ASSUME_NONNULL_END

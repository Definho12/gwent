#ifndef GWENT_OPUS_CORE_H_
#define GWENT_OPUS_CORE_H_

#include <stddef.h>
#include <stdint.h>

// Codifica PCM 16 bits, mono, 48 kHz em Ogg Opus. *out_data deve ser liberado com free().
int gw_opus_encode(const int16_t* pcm, int samples, int bitrate, uint8_t** out_data,
                   size_t* out_size, int* out_preskip);

#endif

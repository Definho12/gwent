#ifndef GWENT_YUV_CORE_H_
#define GWENT_YUV_CORE_H_

#include <stdint.h>

// YUV 4:2:0 (planos com rowStride/pixelStride do Android) → ARGB 0xAARRGGBB,
// reduzido para out_w×out_h (tamanho já girado) e girado em 0/90/180/270 graus.
void gw_yuv_to_argb(const uint8_t* y, const uint8_t* u, const uint8_t* v, int y_row,
                    int uv_row, int uv_pix, int crop_l, int crop_t, int crop_w, int crop_h,
                    int rotation, int out_w, int out_h, uint32_t* out, int bt709,
                    int full_range);

#endif

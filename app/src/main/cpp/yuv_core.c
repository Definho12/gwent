// Converte um quadro de vídeo YUV 4:2:0 (como o MediaCodec entrega) em ARGB,
// já reduzido para o tamanho de saída e girado conforme o vídeo.
#include "yuv_core.h"

#include <stddef.h>

static inline int clamp255(int v) { return v < 0 ? 0 : (v > 255 ? 255 : v); }

void gw_yuv_to_argb(const uint8_t* y, const uint8_t* u, const uint8_t* v, int y_row,
                    int uv_row, int uv_pix, int crop_l, int crop_t, int crop_w, int crop_h,
                    int rotation, int out_w, int out_h, uint32_t* out, int bt709,
                    int full_range) {
  // coeficientes em ponto fixo (×1024)
  int cy, crv, cgu, cgv, cbu, yoff;
  if (full_range) {
    yoff = 0; cy = 1024;
    if (bt709) { crv = 1613; cgu = 192; cgv = 479; cbu = 1900; }
    else       { crv = 1436; cgu = 352; cgv = 731; cbu = 1815; }
  } else {
    yoff = 16; cy = 1192;
    if (bt709) { crv = 1836; cgu = 218; cgv = 546; cbu = 2163; }
    else       { crv = 1634; cgu = 401; cgv = 833; cbu = 2066; }
  }
  // tamanho da saída no sentido do vídeo "deitado" (antes de girar)
  const int rotated = (rotation == 90 || rotation == 270);
  const int sw = rotated ? out_h : out_w;  // largura correspondente na origem
  const int sh = rotated ? out_w : out_h;
  const float fx = (float)crop_w / sw;     // pixels da origem por pixel da saída
  const float fy = (float)crop_h / sh;
  // amostragem 2×2 dentro da área de cada pixel (suaviza ao reduzir)
  const float ox[2] = {0.25f, 0.75f};

  for (int dy = 0; dy < out_h; ++dy) {
    for (int dx = 0; dx < out_w; ++dx) {
      // posição na imagem não girada
      int a, b;  // coluna e linha na saída não girada
      switch (rotation) {
        case 90:  a = dy;            b = out_w - 1 - dx; break;
        case 180: a = out_w - 1 - dx; b = out_h - 1 - dy; break;
        case 270: a = out_h - 1 - dy; b = dx;            break;
        default:  a = dx;            b = dy;            break;
      }
      int ysum = 0;
      for (int j = 0; j < 2; ++j) {
        int sy = (int)((b + ox[j]) * fy);
        if (sy >= crop_h) sy = crop_h - 1;
        const uint8_t* row = y + (size_t)(crop_t + sy) * y_row + crop_l;
        for (int i = 0; i < 2; ++i) {
          int sx = (int)((a + ox[i]) * fx);
          if (sx >= crop_w) sx = crop_w - 1;
          ysum += row[sx];
        }
      }
      int Y = ysum >> 2;
      int cx = (int)((a + 0.5f) * fx);
      int cyy = (int)((b + 0.5f) * fy);
      if (cx >= crop_w) cx = crop_w - 1;
      if (cyy >= crop_h) cyy = crop_h - 1;
      size_t uvi = (size_t)((crop_t + cyy) >> 1) * uv_row + (size_t)((crop_l + cx) >> 1) * uv_pix;
      int U = u[uvi] - 128;
      int V = v[uvi] - 128;
      int yy = (Y - yoff) * cy;
      int r = clamp255((yy + crv * V + 512) >> 10);
      int g = clamp255((yy - cgu * U - cgv * V + 512) >> 10);
      int bl = clamp255((yy + cbu * U + 512) >> 10);
      out[(size_t)dy * out_w + dx] = 0xFF000000u | ((uint32_t)r << 16) | ((uint32_t)g << 8) | (uint32_t)bl;
    }
  }
}

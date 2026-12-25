// Som das figurinhas: PCM mono 48 kHz → Opus dentro de um arquivo Ogg (.opus),
// no formato que o WhatsApp pede (github.com/WhatsApp/stickers, "Sticker sounds").
// O arquivo Ogg é escrito aqui mesmo, sem libogg, para garantir que a contagem de
// amostras (granule position) cresça sem buracos: cada pacote soma exatamente 960.
#include "opus_core.h"

#include <stdlib.h>
#include <string.h>

#include "opus.h"

#define RATE 48000
#define FRAME 960            // 20 ms a 48 kHz
#define PACKETS_PER_PAGE 50  // ~1 s de som por página
#define MAX_PACKET 1500

typedef struct {
  uint8_t* data;
  size_t size, cap;
} Buf;

static int buf_put(Buf* b, const void* p, size_t n) {
  if (b->size + n > b->cap) {
    size_t cap = b->cap ? b->cap * 2 : 65536;
    while (cap < b->size + n) cap *= 2;
    uint8_t* d = (uint8_t*)realloc(b->data, cap);
    if (d == NULL) return 0;
    b->data = d;
    b->cap = cap;
  }
  memcpy(b->data + b->size, p, n);
  b->size += n;
  return 1;
}

static uint32_t crc_table[256];
static int crc_ready = 0;

static void crc_init(void) {
  for (uint32_t i = 0; i < 256; ++i) {
    uint32_t r = i << 24;
    for (int k = 0; k < 8; ++k) r = (r & 0x80000000u) ? (r << 1) ^ 0x04C11DB7u : (r << 1);
    crc_table[i] = r;
  }
  crc_ready = 1;
}

static uint32_t ogg_crc(const uint8_t* p, size_t n) {
  uint32_t crc = 0;
  for (size_t i = 0; i < n; ++i) crc = (crc << 8) ^ crc_table[((crc >> 24) ^ p[i]) & 0xFF];
  return crc;
}

static void le16(uint8_t* p, uint32_t v) { p[0] = v & 0xFF; p[1] = (v >> 8) & 0xFF; }
static void le32(uint8_t* p, uint32_t v) { le16(p, v); le16(p + 2, v >> 16); }
static void le64(uint8_t* p, uint64_t v) { le32(p, (uint32_t)v); le32(p + 4, (uint32_t)(v >> 32)); }

// Escreve uma página Ogg com os pacotes dados.
static int write_page(Buf* out, uint32_t serial, uint32_t seq, uint8_t flags, uint64_t granule,
                      const uint8_t* const* packets, const int* sizes, int count) {
  uint8_t lacing[255];
  int nseg = 0;
  size_t body = 0;
  for (int i = 0; i < count; ++i) {
    int s = sizes[i];
    while (s >= 255) {
      if (nseg >= 255) return 0;
      lacing[nseg++] = 255;
      s -= 255;
    }
    if (nseg >= 255) return 0;
    lacing[nseg++] = (uint8_t)s;
    body += (size_t)sizes[i];
  }
  size_t hdr = 27 + (size_t)nseg;
  uint8_t* page = (uint8_t*)malloc(hdr + body);
  if (page == NULL) return 0;
  memcpy(page, "OggS", 4);
  page[4] = 0;      // versão
  page[5] = flags;  // 2 = início, 4 = fim
  le64(page + 6, granule);
  le32(page + 14, serial);
  le32(page + 18, seq);
  le32(page + 22, 0);  // CRC, preenchido abaixo
  page[26] = (uint8_t)nseg;
  memcpy(page + 27, lacing, (size_t)nseg);
  size_t off = hdr;
  for (int i = 0; i < count; ++i) {
    memcpy(page + off, packets[i], (size_t)sizes[i]);
    off += (size_t)sizes[i];
  }
  le32(page + 22, ogg_crc(page, hdr + body));
  int ok = buf_put(out, page, hdr + body);
  free(page);
  return ok;
}

int gw_opus_encode(const int16_t* pcm, int samples, int bitrate, uint8_t** out_data,
                   size_t* out_size, int* out_preskip) {
  *out_data = NULL;
  *out_size = 0;
  if (samples <= 0) return 0;
  if (!crc_ready) crc_init();

  int err = 0;
  OpusEncoder* enc = opus_encoder_create(RATE, 1, OPUS_APPLICATION_AUDIO, &err);
  if (enc == NULL || err != OPUS_OK) return 0;
  opus_encoder_ctl(enc, OPUS_SET_BITRATE(bitrate));
  opus_encoder_ctl(enc, OPUS_SET_VBR(1));
  opus_encoder_ctl(enc, OPUS_SET_COMPLEXITY(10));
  opus_encoder_ctl(enc, OPUS_SET_SIGNAL(OPUS_AUTO));
  opus_int32 lookahead = 0;
  opus_encoder_ctl(enc, OPUS_GET_LOOKAHEAD(&lookahead));
  const int preskip = (int)lookahead;

  Buf out = {0};
  const uint32_t serial = 0x47574E54;  // "GWNT"
  uint32_t seq = 0;
  int ok = 1;

  // Cabeçalho OpusHead (página própria, marcada como início)
  uint8_t head[19];
  memcpy(head, "OpusHead", 8);
  head[8] = 1;   // versão
  head[9] = 1;   // mono
  le16(head + 10, (uint32_t)preskip);
  le32(head + 12, RATE);
  le16(head + 16, 0);  // ganho
  head[18] = 0;        // mapeamento de canais
  const uint8_t* p0 = head;
  int s0 = (int)sizeof(head);
  ok = ok && write_page(&out, serial, seq++, 2, 0, &p0, &s0, 1);

  // Cabeçalho OpusTags (sem metadados além do nome do programa)
  const char* vendor = "Gwent";
  uint8_t tags[8 + 4 + 5 + 4];
  memcpy(tags, "OpusTags", 8);
  le32(tags + 8, 5);
  memcpy(tags + 12, vendor, 5);
  le32(tags + 17, 0);
  const uint8_t* p1 = tags;
  int s1 = (int)sizeof(tags);
  ok = ok && write_page(&out, serial, seq++, 0, 0, &p1, &s1, 1);

  // Áudio: completa com silêncio no fim para o codificador "empurrar" as últimas amostras
  const int total = samples + preskip;
  const int frames = (total + FRAME - 1) / FRAME;
  const uint64_t final_granule = (uint64_t)preskip + (uint64_t)samples;
  int16_t frame_pcm[FRAME];
  uint8_t* packets = (uint8_t*)malloc((size_t)PACKETS_PER_PAGE * MAX_PACKET);
  const uint8_t* ptrs[PACKETS_PER_PAGE];
  int sizes[PACKETS_PER_PAGE];
  int in_page = 0;
  uint64_t granule = 0;
  if (packets == NULL) ok = 0;

  for (int f = 0; ok && f < frames; ++f) {
    for (int i = 0; i < FRAME; ++i) {
      int idx = f * FRAME + i;
      frame_pcm[i] = idx < samples ? pcm[idx] : 0;
    }
    uint8_t* dst = packets + (size_t)in_page * MAX_PACKET;
    int n = opus_encode(enc, frame_pcm, FRAME, dst, MAX_PACKET);
    if (n < 0) { ok = 0; break; }
    ptrs[in_page] = dst;
    sizes[in_page] = n;
    in_page++;
    granule += FRAME;
    const int last = (f == frames - 1);
    if (in_page == PACKETS_PER_PAGE || last) {
      // a última página diz exatamente onde o som termina (o resto é descartado)
      uint64_t g = last ? final_granule : granule;
      ok = write_page(&out, serial, seq++, last ? 4 : 0, g, ptrs, sizes, in_page);
      in_page = 0;
    }
  }
  free(packets);
  opus_encoder_destroy(enc);
  if (!ok) {
    free(out.data);
    return 0;
  }
  *out_data = out.data;
  *out_size = out.size;
  if (out_preskip) *out_preskip = preskip;
  return 1;
}

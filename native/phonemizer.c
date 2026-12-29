// Phonemizes text with espeak-ng for Piper voices, the way piper-phonemize does.
// Usage: libespeakng-phonemize.so --data-dir DIR --voice VOICE < text
// Writes one sentence per line as UTF-8 IPA phonemes, with punctuation.
#include <espeak-ng/speak_lib.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define CLAUSE_INTONATION_FULL_STOP 0x00000000
#define CLAUSE_INTONATION_COMMA 0x00001000
#define CLAUSE_INTONATION_QUESTION 0x00002000
#define CLAUSE_INTONATION_EXCLAMATION 0x00003000
#define CLAUSE_TYPE_CLAUSE 0x00040000
#define CLAUSE_TYPE_SENTENCE 0x00080000
#define CLAUSE_PERIOD (40 | CLAUSE_INTONATION_FULL_STOP | CLAUSE_TYPE_SENTENCE)
#define CLAUSE_COMMA (20 | CLAUSE_INTONATION_COMMA | CLAUSE_TYPE_CLAUSE)
#define CLAUSE_QUESTION (40 | CLAUSE_INTONATION_QUESTION | CLAUSE_TYPE_SENTENCE)
#define CLAUSE_EXCLAMATION (45 | CLAUSE_INTONATION_EXCLAMATION | CLAUSE_TYPE_SENTENCE)
#define CLAUSE_COLON (30 | CLAUSE_INTONATION_FULL_STOP | CLAUSE_TYPE_CLAUSE)
#define CLAUSE_SEMICOLON (30 | CLAUSE_INTONATION_COMMA | CLAUSE_TYPE_CLAUSE)

typedef struct { char *data; size_t len, cap; } Buf;

static void append(Buf *b, const char *s, size_t n) {
  if (b->len + n + 1 > b->cap) {
    size_t cap = b->cap ? b->cap : 256;
    while (cap < b->len + n + 1) cap *= 2;
    char *p = realloc(b->data, cap);
    if (!p) { fprintf(stderr, "out of memory\n"); exit(2); }
    b->data = p; b->cap = cap;
  }
  memcpy(b->data + b->len, s, n);
  b->len += n;
  b->data[b->len] = 0;
}
static void putc1(Buf *b, char c) { append(b, &c, 1); }

static char *read_all(FILE *in, size_t *len) {
  size_t cap = 4096, n = 0;
  char *data = malloc(cap);
  if (!data) { fprintf(stderr, "out of memory\n"); exit(2); }
  int c;
  while ((c = fgetc(in)) != EOF) {
    if (n + 1 >= cap) { cap *= 2; char *p = realloc(data, cap); if (!p) { fprintf(stderr, "out of memory\n"); exit(2); } data = p; }
    data[n++] = (char)c;
  }
  data[n] = 0;
  if (len) *len = n;
  return data;
}

// Drops espeak language switches such as "(en)".
static void append_filtered(Buf *out, const char *s) {
  int in_flag = 0;
  for (const char *p = s; *p; p++) {
    if (in_flag) { if (*p == ')') in_flag = 0; }
    else if (*p == '(') in_flag = 1;
    else putc1(out, *p);
  }
}

int main(int argc, char **argv) {
  const char *data_dir = NULL, *voice = "en-us";
  for (int i = 1; i < argc; i++) {
    if (strcmp(argv[i], "--data-dir") == 0 && i + 1 < argc) data_dir = argv[++i];
    else if (strcmp(argv[i], "--voice") == 0 && i + 1 < argc) voice = argv[++i];
    else { fprintf(stderr, "usage: %s --data-dir DIR --voice VOICE\n", argv[0]); return 2; }
  }
  if (!data_dir) { fprintf(stderr, "--data-dir is required\n"); return 2; }
  int rate = espeak_Initialize(AUDIO_OUTPUT_SYNCHRONOUS, 0, data_dir, espeakINITIALIZE_DONT_EXIT);
  if (rate <= 0) { fprintf(stderr, "cannot load espeak-ng data from %s\n", data_dir); return 2; }
  if (espeak_SetVoiceByName(voice) != EE_OK) { fprintf(stderr, "unknown espeak-ng voice: %s\n", voice); return 2; }

  char *text = read_all(stdin, NULL);
  if (!text[0]) { free(text); return 0; }
  const void *input = text;
  Buf sentence = {0};
  while (input != NULL) {
    int terminator = 0;
    const char *ph = espeak_TextToPhonemesWithTerminator(&input, espeakCHARS_AUTO,
                                                         espeakPHONEMES_IPA, &terminator);
    if (ph) append_filtered(&sentence, ph);
    int punctuation = terminator & 0x000FFFFF;
    if (punctuation == CLAUSE_PERIOD) putc1(&sentence, '.');
    else if (punctuation == CLAUSE_QUESTION) putc1(&sentence, '?');
    else if (punctuation == CLAUSE_EXCLAMATION) putc1(&sentence, '!');
    else if (punctuation == CLAUSE_COMMA) { putc1(&sentence, ','); putc1(&sentence, ' '); }
    else if (punctuation == CLAUSE_COLON) { putc1(&sentence, ':'); putc1(&sentence, ' '); }
    else if (punctuation == CLAUSE_SEMICOLON) { putc1(&sentence, ';'); putc1(&sentence, ' '); }
    if ((terminator & CLAUSE_TYPE_SENTENCE) == CLAUSE_TYPE_SENTENCE && sentence.len > 0) {
      fwrite(sentence.data, 1, sentence.len, stdout);
      putchar('\n');
      sentence.len = 0;
      if (sentence.data) sentence.data[0] = 0;
    }
  }
  if (sentence.len > 0) { fwrite(sentence.data, 1, sentence.len, stdout); putc('\n', stdout); }
  free(sentence.data);
  free(text);
  return 0;
}

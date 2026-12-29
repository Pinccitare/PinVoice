import { afterEach, describe, expect, it } from 'vitest';
import {
  isRecordingEffectivelySilent,
  isRecordingSilentOrEmpty,
  isRecordingTooShort,
  MIN_AUDIO_BYTES,
  pickSupportedAudioMimeType,
} from '../lib/audioRecorder';

describe('audioRecorder — segurança de silêncio e fallback Safari/iOS', () => {
  const originalMediaRecorder = globalThis.MediaRecorder;

  afterEach(() => {
    Object.defineProperty(globalThis, 'MediaRecorder', {
      configurable: true,
      value: originalMediaRecorder,
    });
  });

  it('descarta apenas áudios menores que 3,5s', () => {
    expect(isRecordingTooShort(3499)).toBe(true);
    expect(isRecordingTooShort(3500)).toBe(false);
  });

  it('detecta silêncio digital absoluto sem descartar fala baixa nem poucas amostras', () => {
    expect(isRecordingEffectivelySilent(0, 12)).toBe(true);
    expect(isRecordingEffectivelySilent(0.004, 15)).toBe(true);
    // Poucas amostras nunca descartam (evita falso positivo se aba ficou em background)
    expect(isRecordingEffectivelySilent(0, 5)).toBe(false);
    // Fala baixa real (delta acima de 0.008) é sempre preservada
    expect(isRecordingEffectivelySilent(0.015, 20)).toBe(false);
  });

  it('marca como vazio/silencioso blob abaixo de MIN_AUDIO_BYTES ou flag isSilent', () => {
    const tiny = new Blob([new Uint8Array(100)], { type: 'audio/webm' });
    const normal = new Blob([new Uint8Array(MIN_AUDIO_BYTES + 10)], { type: 'audio/webm' });
    expect(isRecordingSilentOrEmpty({ blob: tiny, isSilent: false })).toBe(true);
    expect(isRecordingSilentOrEmpty({ blob: normal, isSilent: true })).toBe(true);
    expect(isRecordingSilentOrEmpty({ blob: normal, isSilent: false })).toBe(false);
  });

  it('retorna undefined quando nenhum mimeType preferido é suportado (Safari/iOS usa padrão nativo)', () => {
    Object.defineProperty(globalThis, 'MediaRecorder', {
      configurable: true,
      value: { isTypeSupported: () => false },
    });
    expect(pickSupportedAudioMimeType()).toBeUndefined();
  });

  it('seleciona audio/mp4 quando webm não é suportado', () => {
    Object.defineProperty(globalThis, 'MediaRecorder', {
      configurable: true,
      value: { isTypeSupported: (mime: string) => mime === 'audio/mp4' },
    });
    expect(pickSupportedAudioMimeType()).toBe('audio/mp4');
  });
});

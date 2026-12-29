/**
 * Captura efêmera de áudio no navegador (RAM apenas).
 * Nenhum áudio é persistido em disco ou Storage de nuvem.
 */

export const MIN_RECORDING_DURATION_MS = 3500;
export const MIN_AUDIO_BYTES = 4000;
/** Limiar ultra-conservador de silêncio digital absoluto (0..1 de amplitude normalizada). */
export const MIN_SILENCE_PEAK_DELTA = 0.008;
const SILENCE_MIN_SAMPLED_FRAMES = 10;

export function isRecordingTooShort(durationMs: number): boolean {
  return durationMs < MIN_RECORDING_DURATION_MS;
}

export function isRecordingEffectivelySilent(
  peakDelta: number,
  sampledFrames: number,
): boolean {
  return sampledFrames >= SILENCE_MIN_SAMPLED_FRAMES && peakDelta < MIN_SILENCE_PEAK_DELTA;
}

export function isRecordingSilentOrEmpty(audio: Pick<RecordedAudio, 'blob' | 'isSilent'>): boolean {
  return Boolean(audio.isSilent) || audio.blob.size < MIN_AUDIO_BYTES;
}

export interface RecordedAudio {
  blob: Blob;
  mimeType: string;
  durationSec: number;
  durationMs: number;
  isSilent?: boolean;
}

const PREFERRED_MIME_TYPES = [
  'audio/webm;codecs=opus',
  'audio/webm',
  'audio/mp4',
  'audio/ogg;codecs=opus',
];

export function pickSupportedAudioMimeType(): string | undefined {
  if (typeof MediaRecorder === 'undefined') return undefined;
  if (typeof MediaRecorder.isTypeSupported !== 'function') return undefined;
  for (const mime of PREFERRED_MIME_TYPES) {
    if (MediaRecorder.isTypeSupported(mime)) {
      return mime;
    }
  }
  return undefined;
}

export class EphemeralAudioRecorder {
  private mediaRecorder: MediaRecorder | null = null;
  private stream: MediaStream | null = null;
  private audioContext: AudioContext | null = null;
  private sourceNode: MediaStreamAudioSourceNode | null = null;
  private analyser: AnalyserNode | null = null;
  private silenceTimer: number | null = null;
  private peakDelta = 0;
  private sampledFrames = 0;
  private chunks: Blob[] = [];
  private startedAt = 0;
  private activeMimeType = 'audio/webm';

  /**
   * Varredura de segurança na memória local antes de abrir nova gravação.
   */
  public purgeMemoryBuffers(): void {
    if (this.silenceTimer !== null) {
      window.clearInterval(this.silenceTimer);
      this.silenceTimer = null;
    }
    this.peakDelta = 0;
    this.sampledFrames = 0;
    this.chunks = [];
    if (this.sourceNode) {
      try {
        this.sourceNode.disconnect();
      } catch {
        // Ignora erro ao desconectar node
      }
      this.sourceNode = null;
    }
    if (this.stream) {
      this.stream.getTracks().forEach((t) => t.stop());
      this.stream = null;
    }
    if (this.audioContext) {
      this.audioContext.close().catch(() => {});
      this.audioContext = null;
    }
    this.analyser = null;
    if (this.mediaRecorder) {
      this.mediaRecorder.ondataavailable = null;
      this.mediaRecorder.onstop = null;
      this.mediaRecorder.onerror = null;
      this.mediaRecorder = null;
    }
  }

  public getAnalyser(): AnalyserNode | null {
    return this.analyser;
  }

  public async start(): Promise<void> {
    this.purgeMemoryBuffers();

    try {
      this.stream = await navigator.mediaDevices.getUserMedia({
        audio: {
          channelCount: 1,
          sampleRate: 16000,
          echoCancellation: true,
          noiseSuppression: true,
          autoGainControl: true,
        },
      });

      // Configura AnalyserNode para onda sonora em tempo real + detecção ultra-conservadora de silêncio
      const AudioCtx =
        window.AudioContext ||
        (window as unknown as { webkitAudioContext: typeof AudioContext }).webkitAudioContext;
      if (AudioCtx) {
        this.audioContext = new AudioCtx();
        if (this.audioContext.state === 'suspended') {
          this.audioContext.resume().catch(() => {});
        }
        this.sourceNode = this.audioContext.createMediaStreamSource(this.stream);
        this.analyser = this.audioContext.createAnalyser();
        this.analyser.fftSize = 64;
        this.sourceNode.connect(this.analyser);

        const timeData = new Uint8Array(this.analyser.fftSize);
        this.silenceTimer = window.setInterval(() => {
          if (!this.analyser) return;
          this.analyser.getByteTimeDomainData(timeData);
          let maxDev = 0;
          for (let i = 0; i < timeData.length; i++) {
            const dev = Math.abs(timeData[i] - 128) / 128;
            if (dev > maxDev) maxDev = dev;
          }
          if (maxDev > this.peakDelta) this.peakDelta = maxDev;
          this.sampledFrames += 1;
        }, 200);
      }

      const preferredMime = pickSupportedAudioMimeType();
      const options: MediaRecorderOptions = {
        audioBitsPerSecond: 16000, // ~120 KB/min, ultra-leve e rápido para upload clínico
      };
      if (preferredMime) {
        options.mimeType = preferredMime;
      }

      this.mediaRecorder = new MediaRecorder(this.stream, options);
      this.activeMimeType = this.mediaRecorder.mimeType || preferredMime || 'audio/webm';

      this.chunks = [];
      this.mediaRecorder.ondataavailable = (event) => {
        if (event.data && event.data.size > 0) {
          this.chunks.push(event.data);
        }
      };

      this.startedAt = Date.now();
      // Safari/iOS com audio/mp4 funciona melhor com timeslice maior
      const timesliceMs = this.activeMimeType.includes('mp4') ? 1000 : 250;
      this.mediaRecorder.start(timesliceMs);
    } catch (err) {
      this.purgeMemoryBuffers();
      throw err;
    }
  }

  public async stop(): Promise<RecordedAudio> {
    return new Promise((resolve, reject) => {
      if (!this.mediaRecorder || this.mediaRecorder.state === 'inactive') {
        this.purgeMemoryBuffers();
        reject(new Error('Nenhuma gravação ativa.'));
        return;
      }

      const recorder = this.mediaRecorder;
      const measuredPeak = this.peakDelta;
      const measuredFrames = this.sampledFrames;

      recorder.onstop = () => {
        const durationMs = Math.max(0, Date.now() - this.startedAt);
        const durationSec = Math.max(1, Math.round(durationMs / 1000));
        const resolvedMime = recorder.mimeType || this.activeMimeType || 'audio/webm';
        const cleanMime = resolvedMime.split(';')[0] || 'audio/webm';
        const blob = new Blob(this.chunks, { type: cleanMime });
        const isSilent = isRecordingEffectivelySilent(measuredPeak, measuredFrames);
        // Zera imediatamente os chunks internos em RAM
        this.purgeMemoryBuffers();
        resolve({
          blob,
          mimeType: cleanMime,
          durationSec,
          durationMs,
          isSilent,
        });
      };

      recorder.onerror = () => {
        this.purgeMemoryBuffers();
        reject(new Error('Falha ao finalizar gravação de áudio.'));
      };

      recorder.stop();
    });
  }

  public cancel(): void {
    if (this.mediaRecorder && this.mediaRecorder.state !== 'inactive') {
      this.mediaRecorder.ondataavailable = null;
      this.mediaRecorder.onstop = null;
      this.mediaRecorder.onerror = null;
      this.mediaRecorder.stop();
    }
    this.purgeMemoryBuffers();
  }
}

export async function blobToBase64(blob: Blob): Promise<string> {
  const buffer = await blob.arrayBuffer();
  const bytes = new Uint8Array(buffer);
  let binary = '';
  const chunkSize = 0x8000;
  for (let i = 0; i < bytes.length; i += chunkSize) {
    binary += String.fromCharCode(...bytes.subarray(i, i + chunkSize));
  }
  return btoa(binary);
}

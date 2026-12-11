import { mkdirSync, writeFileSync } from 'node:fs';

/** Synthesizes ProjectFlow's original two-pulse chime and quiet trailing resonance. */
const sampleRate = 48000;
const duration = 0.84;
const samples = new Float64Array(Math.round(sampleRate * duration));
const voices = [
  { start: 0.025, frequency: 659.255, strength: 0.47, decay: 0.12 },
  { start: 0.205, frequency: 880, strength: 0.38, decay: 0.14 },
  { start: 0.345, frequency: 1108.731, strength: 0.085, decay: 0.17 },
];

for (let index = 0; index < samples.length; index++) {
  const time = index / sampleRate;
  for (const voice of voices) {
    const age = time - voice.start;
    if (age <= 0) continue;
    const attack = 1 - Math.exp(-age / 0.009);
    const envelope = attack * attack * Math.exp(-age / voice.decay);
    const fundamental = Math.sin(2 * Math.PI * voice.frequency * age + 0.32 * Math.exp(-age / 0.035));
    const overtone = 0.13 * Math.sin(2 * Math.PI * voice.frequency * 2.003 * age) * Math.exp(-age / 0.075);
    const shimmer = 0.035 * Math.sin(2 * Math.PI * voice.frequency * 3.97 * age) * Math.exp(-age / 0.04);
    samples[index] += voice.strength * envelope * (fundamental + overtone + shimmer);
  }
  const fade = Math.min(1, (duration - time) / 0.1);
  samples[index] *= Math.sin(fade * Math.PI / 2) ** 2;
}

const peak = Math.max(...samples.map(Math.abs));
const wav = Buffer.alloc(44 + samples.length * 2);
wav.write('RIFF', 0);
wav.writeUInt32LE(wav.length - 8, 4);
wav.write('WAVEfmt ', 8);
wav.writeUInt32LE(16, 16);
wav.writeUInt16LE(1, 20);
wav.writeUInt16LE(1, 22);
wav.writeUInt32LE(sampleRate, 24);
wav.writeUInt32LE(sampleRate * 2, 28);
wav.writeUInt16LE(2, 32);
wav.writeUInt16LE(16, 34);
wav.write('data', 36);
wav.writeUInt32LE(samples.length * 2, 40);
for (let index = 0; index < samples.length; index++) {
  wav.writeInt16LE(Math.round(samples[index] / peak * 0.58 * 32767), 44 + index * 2);
}
const destination = new URL('../src/assets/projectflow-notification.wav', import.meta.url);
mkdirSync(new URL('../src/assets/', import.meta.url), { recursive: true });
writeFileSync(destination, wav);
process.stdout.write(`ProjectFlow chime: ${duration}s, ${sampleRate}Hz, mono PCM16, ${wav.length} bytes\n`);

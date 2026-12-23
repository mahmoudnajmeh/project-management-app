import { copyFileSync, mkdirSync } from 'node:fs';

const approvedRecording = new URL('./assets/ProjectFlow_Soft_Chime.wav', import.meta.url);
const destination = new URL('../src/assets/projectflow-notification.wav', import.meta.url);
mkdirSync(new URL('../src/assets/', import.meta.url), { recursive: true });
copyFileSync(approvedRecording, destination);
process.stdout.write('Restored the approved ProjectFlow soft chime without modifying its WAV data.\n');

import { useEffect, useMemo, useState } from 'react';

export const WORD_REVEAL_INTERVAL = 40;

/** Preserves Markdown and whitespace while bounding even long answers to 100 word-group steps. */
export function wordRevealSteps(content: string): number[] {
  const words = Array.from(content.matchAll(/\S+\s*/g), match => match.index + match[0].length);
  const groupSize = Math.max(3, Math.ceil(words.length / 100));
  return words.filter((_, index) => (index + 1) % groupSize === 0 || index === words.length - 1);
}

export function useProgressiveText(content: string | null, version: unknown = content) {
  const steps = useMemo(() => wordRevealSteps(content ?? ''), [content]);
  const [frame, setFrame] = useState<{ version: unknown; end: number }>({ version: null, end: 0 });
  const reducedMotion = window.matchMedia?.('(prefers-reduced-motion: reduce)').matches ?? false;
  const end = reducedMotion || steps.length === 0 ? content?.length ?? 0 : frame.version === version ? frame.end : steps[0];

  useEffect(() => {
    if (content === null || reducedMotion || steps.length === 0) return;
    const started = performance.now();
    let timer: ReturnType<typeof setTimeout>;
    const update = () => {
      const step = Math.min(steps.length - 1, Math.floor((performance.now() - started) / WORD_REVEAL_INTERVAL));
      setFrame({ version, end: steps[step] });
      if (step < steps.length - 1) timer = setTimeout(update, WORD_REVEAL_INTERVAL);
    };
    update();
    return () => clearTimeout(timer);
  }, [content, version, steps, reducedMotion]);

  return { text: content?.slice(0, end) ?? '', isRevealing: content !== null && end < content.length };
}

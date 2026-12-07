import type { ComponentChildren } from 'preact';
import { useEffect, useRef, useState } from 'preact/hooks';
import { ApiError } from '../api/client';
import type { ConfigChange, ConfigView } from '../api/types';
import { Banner } from '../ui/Banner';
import { CopyButton } from '../ui/CopyButton';
import { Dialog } from '../ui/Dialog';
import { Diff } from '../ui/Diff';
import { Skeleton } from '../ui/Skeleton';
import { showToast } from '../ui/Toast';
import styles from './ConfirmEdit.module.css';
import { editsOn, runEdit } from './edit';
import { useReload } from './HowToChange';

type Trial = {
  send: (dryRun: boolean) => Promise<ConfigChange>;
  inputs?: string;
  explain?: undefined;
  onConfirm?: undefined;
};

type Plain = {
  explain: string;
  onConfirm: () => Promise<unknown>;
  send?: undefined;
  inputs?: undefined;
};

type ConfirmEditProps = (Trial | Plain) & {
  title: string;
  children: ComponentChildren;
  config: ConfigView;
  warning?: string;
  note?: string;
  disabled?: boolean;
  confirmLabel: string;
  onChanged: () => void;
  onClose: () => void;
};

const firstWrite =
  'This is the first change made from the console. fennas.yaml will be rewritten in a fixed layout and its comments will be lost. The file as it is now is kept beside it as fennas.yaml.original.';

const editsOffSentence =
  "Edits are off, so the console can't write this. Make the change in the file, then reload.";

export function ConfirmEdit({
  title,
  children,
  send,
  inputs,
  explain,
  onConfirm,
  config,
  warning,
  note,
  disabled = false,
  confirmLabel,
  onChanged,
  onClose,
}: ConfirmEditProps) {
  const [change, setChange] = useState<ConfigChange | null>(null);
  const [reviewing, setReviewing] = useState(false);
  const [writing, setWriting] = useState(false);
  const [problem, setProblem] = useState<string | null>(null);
  const cancel = useRef<HTMLButtonElement>(null);
  const confirm = useRef<HTMLButtonElement>(null);
  const latest = useRef(0);
  const opened = useRef(false);
  const reload = useReload(() => {
    onChanged();
    onClose();
  });
  const on = editsOn(config);

  async function review() {
    if (!send) {
      return;
    }
    latest.current += 1;
    const mine = latest.current;
    setReviewing(true);
    setProblem(null);
    try {
      const result = await send(true);
      if (mine === latest.current) {
        setChange(result);
        setReviewing(false);
      }
    } catch (failure) {
      if (mine !== latest.current) {
        return;
      }
      if (failure instanceof ApiError && failure.status === 412) {
        showToast(failure.message, 'error');
        onChanged();
        onClose();
        return;
      }
      setProblem(failure instanceof ApiError ? failure.message : "Couldn't check the change");
      setReviewing(false);
    }
  }

  useEffect(() => {
    (warning ? cancel.current : confirm.current)?.focus();
    if (inputs === undefined) {
      review();
    }
  }, []);

  useEffect(() => {
    if (!opened.current) {
      opened.current = true;
      return;
    }
    latest.current += 1;
    setChange(null);
    setProblem(null);
    setReviewing(false);
  }, [inputs]);

  useEffect(() => {
    if (change && (inputs !== undefined || !warning)) {
      confirm.current?.focus();
    }
  }, [change]);

  async function write() {
    setWriting(true);
    setProblem(null);
    try {
      if (send) {
        await runEdit(() => send(false), onChanged);
      } else {
        await onConfirm?.();
      }
      onClose();
    } catch (failure) {
      setProblem(failure instanceof ApiError ? failure.message : "Couldn't write the change");
      setWriting(false);
    }
  }

  const asking = send !== undefined && inputs !== undefined && change === null;
  const ready = send === undefined || (change !== null && change.changed);
  const showsDiff = change !== null && change.changed;
  const handOver = showsDiff && !on;
  const label = asking
    ? reviewing
      ? 'Reviewing…'
      : 'Review'
    : writing
      ? 'Writing…'
      : confirmLabel;

  return (
    <Dialog title={title} locked={writing} onClose={onClose}>
      <div class={styles.text}>{children}</div>
      {explain !== undefined && (
        <div>
          <h3 class={styles.heading}>What changes in fennas.yaml</h3>
          <p>{explain}</p>
        </div>
      )}
      {send && inputs === undefined && change === null && !problem && (
        <div aria-busy="true">
          <Skeleton height="96px" />
        </div>
      )}
      {showsDiff && (
        <div>
          <h3 class={styles.heading}>
            {on ? 'What changes in fennas.yaml' : 'What to change in fennas.yaml'}
          </h3>
          <Diff text={change.diff} />
        </div>
      )}
      {change && !change.changed && (
        <Banner kind="info">Nothing to change. The config already says this.</Banner>
      )}
      {on && !config.rewritten && (showsDiff || explain !== undefined) && (
        <Banner kind="warn">{firstWrite}</Banner>
      )}
      {warning && <Banner kind="warn">{warning}</Banner>}
      {!warning && note && <Banner kind="info">{note}</Banner>}
      {problem && <Banner kind="error">{problem}</Banner>}
      {handOver && (
        <div class={styles.handOver}>
          <p>{editsOffSentence}</p>
          <CopyButton text={change.diff} />
        </div>
      )}
      {reload.problem && <Banner kind="error">{reload.problem}</Banner>}
      <div class={styles.buttons}>
        <button
          type="button"
          class={styles.cancel}
          ref={cancel}
          disabled={writing}
          onClick={onClose}
        >
          Cancel
        </button>
        {handOver ? (
          <button
            type="button"
            class={styles.confirm}
            disabled={reload.busy}
            onClick={reload.reload}
          >
            Reload
          </button>
        ) : (
          <button
            type="button"
            class={styles.confirm}
            ref={confirm}
            disabled={writing || reviewing || disabled || (!asking && !ready)}
            onClick={asking ? review : write}
          >
            {label}
          </button>
        )}
      </div>
    </Dialog>
  );
}

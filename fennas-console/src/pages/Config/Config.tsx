import { useEffect, useState } from 'preact/hooks';
import { get } from '../../api/client';
import type { BudgetState } from '../../api/types';
import { HowToChange, useReload } from '../../edits/HowToChange';
import type { Snippet } from '../../edits/snippets';
import { Banner } from '../../ui/Banner';
import { Hash } from '../../ui/Hash';
import { PageHeader } from '../../ui/PageHeader';
import { RetryBanner } from '../../ui/RetryBanner';
import { Skeleton } from '../../ui/Skeleton';
import { useConfig } from '../useConfig';
import styles from './Config.module.css';
import { DataClasses } from './DataClasses';
import { Keys } from './Keys';
import { Models } from './Models';
import { Policies } from './Policies';
import { Providers } from './Providers';
import { Tenants } from './Tenants';

const offText =
  'Changes are made in fennas.yaml. Each control here shows the diff to make. Set FENNAS_ADMIN_EDITS=file to let the console write them.';
const onText =
  'The console can change this config. Each change shows its diff first. It rewrites fennas.yaml and keeps each version in config-history.';

function Loading() {
  return (
    <div class={styles.loading} aria-busy="true">
      <Skeleton height="24px" width="40%" />
      <Skeleton height="120px" />
      <Skeleton height="24px" width="40%" />
      <Skeleton height="120px" />
    </div>
  );
}

export function Config() {
  const { config, error, retry } = useConfig();
  const [snippet, setSnippet] = useState<Snippet | null>(null);
  const [budgets, setBudgets] = useState<BudgetState[]>([]);
  const reloading = useReload(retry);

  const managed = config?.edits === 'managed';

  useEffect(() => {
    if (!managed) {
      return;
    }
    let stopped = false;
    get<BudgetState[]>('/budgets')
      .then((list) => {
        if (!stopped) {
          setBudgets(list);
        }
      })
      .catch(() => undefined);
    return () => {
      stopped = true;
    };
  }, [managed, config]);

  return (
    <div class={styles.page}>
      <PageHeader title="Config">
        {config && <Hash value={config.version} />}
        <button
          type="button"
          class={styles.button}
          disabled={reloading.busy}
          onClick={reloading.reload}
        >
          Reload
        </button>
      </PageHeader>
      {config && (
        <p class={styles.mode}>
          <span class={styles.modeLabel}>{managed ? 'Edits: on' : 'Edits: off'}</span>{' '}
          {managed ? onText : offText}
        </p>
      )}
      {reloading.problem && <Banner kind="error">{reloading.problem}</Banner>}
      {error && !config && <RetryBanner error={error} onRetry={retry} />}
      {!config && !error && <Loading />}
      {config && (
        <>
          <Tenants config={config} change={setSnippet} budgets={budgets} onChanged={retry} />
          <Keys config={config} change={setSnippet} onChanged={retry} />
          <Policies config={config} change={setSnippet} onChanged={retry} />
          <Providers config={config} change={setSnippet} />
          <Models config={config} change={setSnippet} />
          <DataClasses config={config} change={setSnippet} />
        </>
      )}
      {snippet && (
        <HowToChange snippet={snippet} onClose={() => setSnippet(null)} onChanged={retry} />
      )}
    </div>
  );
}
import { useState } from 'preact/hooks';
import { put, segment } from '../../api/client';
import type { ConfigChange, ConfigView } from '../../api/types';
import { ConfirmEdit } from '../ConfirmEdit';
import { Field } from '../fields';
import styles from './forms.module.css';

type TenantLimitsProps = {
  config: ConfigView;
  tenant: string;
  onChanged: () => void;
  onClose: () => void;
};

const whole = /^[1-9]\d*$/;

function text(value: number | null): string {
  return value === null ? '' : String(value);
}

function valid(value: string): boolean {
  return value === '' || whole.test(value);
}

function number(value: string): number | null {
  return value === '' ? null : Number(value);
}

export function TenantLimits({ config, tenant, onChanged, onClose }: TenantLimitsProps) {
  const current = config.tenants.find((item) => item.name === tenant)?.limits;
  const [requests, setRequests] = useState(text(current?.requestsPerMinute ?? null));
  const [tokens, setTokens] = useState(text(current?.tokensPerMinute ?? null));
  const [concurrent, setConcurrent] = useState(text(current?.concurrent ?? null));

  const emptied = [
    { name: 'requests a minute', was: current?.requestsPerMinute ?? null, now: requests },
    { name: 'tokens a minute', was: current?.tokensPerMinute ?? null, now: tokens },
    { name: 'calls at once', was: current?.concurrent ?? null, now: concurrent },
  ]
    .filter((limit) => limit.was !== null && limit.now === '')
    .map((limit) => limit.name);

  const warning =
    emptied.length > 0
      ? `${tenant} will have no limit on ${emptied.join(' and ')}. Only its budget holds it back.`
      : undefined;
  const problem = 'A whole number above 0, or empty for no limit';

  return (
    <ConfirmEdit
      title={`Rate limits for ${tenant}`}
      send={(dryRun) =>
        put<ConfigChange>(
          `/tenants/${segment(tenant)}/limits`,
          {
            requestsPerMinute: number(requests),
            tokensPerMinute: number(tokens),
            concurrent: number(concurrent),
          },
          config.version,
          dryRun,
        )
      }
      inputs={`${requests}|${tokens}|${concurrent}`}
      config={config}
      warning={warning}
      disabled={!valid(requests) || !valid(tokens) || !valid(concurrent)}
      confirmLabel="Set limits"
      onChanged={onChanged}
      onClose={onClose}
    >
      <div class={styles.form}>
        <Field
          id="limit-requests"
          label="Requests a minute"
          value={requests}
          inputMode="numeric"
          problem={valid(requests) ? undefined : problem}
          onInput={setRequests}
        />
        <Field
          id="limit-tokens"
          label="Tokens a minute"
          value={tokens}
          inputMode="numeric"
          problem={valid(tokens) ? undefined : problem}
          onInput={setTokens}
        />
        <Field
          id="limit-concurrent"
          label="Calls at once"
          value={concurrent}
          inputMode="numeric"
          problem={valid(concurrent) ? undefined : problem}
          onInput={setConcurrent}
        />
      </div>
    </ConfirmEdit>
  );
}

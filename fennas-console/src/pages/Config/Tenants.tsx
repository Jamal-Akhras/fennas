import { useState } from 'preact/hooks';
import type { BudgetState, BudgetView, LimitsView, TenantView } from '../../api/types';
import { ActionMenu } from '../../edits/ActionMenu';
import { BudgetEdit } from '../../edits/BudgetEdit';
import type { Edit } from '../../edits/Edits';
import { LazyEdits } from '../../edits/LazyEdits';
import { href } from '../../router';
import { DataTable, type Column } from '../../ui/DataTable';
import { Money } from '../../ui/Money';
import styles from './Config.module.css';
import { anchor, Jump, List, Section, type SectionProps } from './Section';

type Budgets = { budgets: BudgetState[]; onChanged: () => void };

function budgetText(budget: BudgetView | null) {
  return budget ? (
    <>
      <Money amount={budget.limit} currency={budget.currency} /> {budget.period}
    </>
  ) : (
    <span class={styles.none}>none</span>
  );
}

function limitsText(limits: LimitsView): string {
  const parts = [
    limits.requestsPerMinute !== null && `${limits.requestsPerMinute} requests/min`,
    limits.tokensPerMinute !== null && `${limits.tokensPerMinute} tokens/min`,
    limits.concurrent !== null && `${limits.concurrent} at once`,
  ].filter(Boolean);
  return parts.length === 0 ? 'none' : parts.join(', ');
}

function asEdit(id: string, tenant: string): Edit | null {
  switch (id) {
    case 'models':
    case 'policy':
    case 'dataClass':
    case 'limits':
    case 'showCosts':
    case 'userHeader':
    case 'removeBudget':
    case 'removeTenant':
      return { kind: id, tenant };
    default:
      return null;
  }
}

export function Tenants({ config, change, budgets, onChanged }: SectionProps & Budgets) {
  const [changing, setChanging] = useState<string | null>(null);
  const [editing, setEditing] = useState<Edit | null>(null);
  const columns: Column<TenantView>[] = [
    {
      key: 'name',
      header: 'Tenant',
      cell: (tenant) => (
        <span id={anchor('tenant', tenant.name)} class={styles.name}>
          <a href={href('flow', { tenant: tenant.name })}>{tenant.name}</a>
        </span>
      ),
    },
    { key: 'class', header: 'Data class', cell: (tenant) => tenant.dataClass ?? '-', priority: 2 },
    {
      key: 'policy',
      header: 'Policy',
      cell: (tenant) => <Jump kind="policy" name={tenant.policy} />,
    },
    {
      key: 'models',
      header: 'Models',
      cell: (tenant) => <List items={tenant.models} />,
      priority: 2,
    },
    {
      key: 'budget',
      header: 'Budget',
      cell: (tenant) => (
        <span class={styles.budget}>
          {budgetText(tenant.budget)}
          <button
            type="button"
            class={styles.button}
            aria-label={`${tenant.budget ? 'Change budget of' : 'Set a budget for'} ${tenant.name}`}
            onClick={() => setChanging(tenant.name)}
          >
            {tenant.budget ? 'Change' : 'Set a budget'}
          </button>
        </span>
      ),
    },
    { key: 'limits', header: 'Limits', cell: (tenant) => limitsText(tenant.limits), priority: 3 },
    {
      key: 'user',
      header: 'User header',
      cell: (tenant) => (tenant.attributesUsers ? 'set' : 'not set'),
      priority: 3,
    },
    {
      key: 'change',
      header: 'Change',
      cell: (tenant) => (
        <ActionMenu
          name={tenant.name}
          options={[
            { id: 'models', label: 'Models' },
            { id: 'policy', label: 'Policy' },
            ...(config.dataClasses.length > 0 ? [{ id: 'dataClass', label: 'Data class' }] : []),
            { id: 'limits', label: 'Rate limits' },
            { id: 'showCosts', label: tenant.showsCosts ? 'Hide costs' : 'Show costs' },
            { id: 'userHeader', label: 'User header' },
            ...(tenant.budget ? [{ id: 'removeBudget', label: 'Remove budget' }] : []),
            { id: 'removeTenant', label: 'Remove tenant' },
          ]}
          onPick={(id) => setEditing(asEdit(id, tenant.name))}
        />
      ),
    },
  ];
  return (
    <Section title="Tenants" name="tenants" config={config} change={change}>
      <div>
        <button type="button" class={styles.button} onClick={() => setEditing({ kind: 'addTenant' })}>
          Add a tenant
        </button>
      </div>
      <DataTable
        label="Tenants"
        columns={columns}
        rows={config.tenants}
        rowKey={(tenant) => tenant.name}
      />
      {editing && (
        <LazyEdits
          edit={editing}
          config={config}
          onChanged={onChanged}
          onClose={() => setEditing(null)}
        />
      )}
      {changing && (
        <BudgetEdit
          config={config}
          tenant={changing}
          state={budgets.find((item) => item.tenant === changing) ?? null}
          onChanged={onChanged}
          onClose={() => setChanging(null)}
        />
      )}
    </Section>
  );
}

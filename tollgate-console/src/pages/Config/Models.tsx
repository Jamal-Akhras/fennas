import type { ConfigView } from '../../api/types';
import { DataTable, type Column } from '../../ui/DataTable';
import styles from './Config.module.css';
import { Jump, List, Section, type SectionProps } from './Section';

export function Models({ config, change }: SectionProps) {
  const columns: Column<ConfigView['models'][number]>[] = [
    { key: 'name', header: 'Model', cell: (model) => model.name },
    {
      key: 'provider',
      header: 'Provider',
      cell: (model) => <Jump kind="provider" name={model.provider} />,
    },
    { key: 'upstream', header: 'Upstream', cell: (model) => model.upstream, priority: 2 },
    {
      key: 'price',
      header: 'Price',
      cell: (model) => (model.free ? 'free' : 'priced'),
      priority: 2,
    },
    { key: 'cap', header: 'Output cap', cell: (model) => model.outputCap ?? '-', priority: 3 },
    {
      key: 'fallback',
      header: 'Fallback',
      cell: (model) => <List items={model.fallback} />,
      priority: 3,
    },
  ];
  return (
    <Section title="Models" name="models" config={config} change={change}>
      <DataTable
        label="Models"
        columns={columns}
        rows={config.models}
        rowKey={(model) => model.name}
      />
    </Section>
  );
}

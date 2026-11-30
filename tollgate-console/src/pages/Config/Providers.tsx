import type { ConfigView } from '../../api/types';
import { DataTable, type Column } from '../../ui/DataTable';
import styles from './Config.module.css';
import { Name, Section, type SectionProps } from './Section';

export function Providers({ config, change }: SectionProps) {
  const columns: Column<ConfigView['providers'][number]>[] = [
    {
      key: 'name',
      header: 'Provider',
      cell: (provider) => <Name kind="provider" name={provider.name} />,
    },
    { key: 'format', header: 'Format', cell: (provider) => provider.format },
    { key: 'host', header: 'Host', cell: (provider) => provider.host },
    { key: 'region', header: 'Region', cell: (provider) => provider.region ?? '-', priority: 2 },
    {
      key: 'concurrent',
      header: 'Concurrency',
      cell: (provider) => provider.concurrent ?? '-',
      priority: 2,
    },
    {
      key: 'apiKey',
      header: 'API key from',
      cell: (provider) => provider.apiKey ?? '-',
      priority: 3,
    },
  ];
  return (
    <Section title="Providers" name="providers" config={config} change={change}>
      <DataTable
        label="Providers"
        columns={columns}
        rows={config.providers}
        rowKey={(provider) => provider.name}
      />
    </Section>
  );
}

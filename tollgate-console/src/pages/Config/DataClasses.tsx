import { DataTable, type Column } from '../../ui/DataTable';
import styles from './Config.module.css';
import { Section, type SectionProps } from './Section';

export function DataClasses({ config, change }: SectionProps) {
  const columns: Column<{ name: string; position: number }>[] = [
    { key: 'position', header: 'Order', cell: (item) => item.position },
    { key: 'name', header: 'Data class', cell: (item) => item.name },
  ];
  const rows = config.dataClasses.map((name, index) => ({ name, position: index + 1 }));
  return (
    <Section title="Data classes" name="dataClasses" config={config} change={change}>
      <DataTable
        label="Data classes"
        columns={columns}
        rows={rows}
        rowKey={(item) => item.name}
        empty={
          <p class={styles.empty}>No data classes. Least to most strict, when there are some.</p>
        }
      />
    </Section>
  );
}

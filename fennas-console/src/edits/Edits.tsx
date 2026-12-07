import type { ConfigView } from '../api/types';
import { RemoveBudget } from './forms/RemoveBudget';
import { ShowCosts } from './forms/ShowCosts';
import { TenantLimits } from './forms/TenantLimits';
import { UserHeader } from './forms/UserHeader';

export type Edit =
  | { kind: 'limits'; tenant: string }
  | { kind: 'removeBudget'; tenant: string }
  | { kind: 'showCosts'; tenant: string }
  | { kind: 'userHeader'; tenant: string };

export type EditsProps = {
  edit: Edit;
  config: ConfigView;
  onChanged: () => void;
  onClose: () => void;
};

export default function Edits({ edit, config, onChanged, onClose }: EditsProps) {
  const shared = { config, tenant: edit.tenant, onChanged, onClose };
  switch (edit.kind) {
    case 'limits':
      return <TenantLimits {...shared} />;
    case 'removeBudget':
      return <RemoveBudget {...shared} />;
    case 'showCosts':
      return <ShowCosts {...shared} />;
    case 'userHeader':
      return <UserHeader {...shared} />;
  }
}

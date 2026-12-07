import type { ConfigView } from '../api/types';
import { AddTenant } from './forms/AddTenant';
import { RemoveBudget } from './forms/RemoveBudget';
import { RemoveTenant } from './forms/RemoveTenant';
import { ShowCosts } from './forms/ShowCosts';
import { TenantDataClass } from './forms/TenantDataClass';
import { TenantLimits } from './forms/TenantLimits';
import { TenantModels } from './forms/TenantModels';
import { TenantPolicy } from './forms/TenantPolicy';
import { UserHeader } from './forms/UserHeader';

export type Edit =
  | { kind: 'addTenant' }
  | {
      kind:
        | 'models'
        | 'policy'
        | 'dataClass'
        | 'limits'
        | 'showCosts'
        | 'userHeader'
        | 'removeBudget'
        | 'removeTenant';
      tenant: string;
    };

export type EditsProps = {
  edit: Edit;
  config: ConfigView;
  onChanged: () => void;
  onClose: () => void;
};

export default function Edits({ edit, config, onChanged, onClose }: EditsProps) {
  if (edit.kind === 'addTenant') {
    return <AddTenant config={config} onChanged={onChanged} onClose={onClose} />;
  }
  const shared = { config, tenant: edit.tenant, onChanged, onClose };
  switch (edit.kind) {
    case 'models':
      return <TenantModels {...shared} />;
    case 'policy':
      return <TenantPolicy {...shared} />;
    case 'dataClass':
      return <TenantDataClass {...shared} />;
    case 'limits':
      return <TenantLimits {...shared} />;
    case 'showCosts':
      return <ShowCosts {...shared} />;
    case 'userHeader':
      return <UserHeader {...shared} />;
    case 'removeBudget':
      return <RemoveBudget {...shared} />;
    case 'removeTenant':
      return <RemoveTenant {...shared} />;
  }
}

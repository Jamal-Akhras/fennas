import type { ConfigView } from '../api/types';
import { AddGuard } from './forms/AddGuard';
import { AddPolicy } from './forms/AddPolicy';
import { AddTenant } from './forms/AddTenant';
import { GuardSettings } from './forms/GuardSettings';
import { PolicyDetector } from './forms/PolicyDetector';
import { PolicyFeature } from './forms/PolicyFeature';
import { RemoveBudget } from './forms/RemoveBudget';
import { RemoveGuard } from './forms/RemoveGuard';
import { RemovePolicy } from './forms/RemovePolicy';
import { RemoveTenant } from './forms/RemoveTenant';
import { ShowCosts } from './forms/ShowCosts';
import { TenantDataClass } from './forms/TenantDataClass';
import { TenantLimits } from './forms/TenantLimits';
import { TenantModels } from './forms/TenantModels';
import { TenantPolicy } from './forms/TenantPolicy';
import { UserHeader } from './forms/UserHeader';

export type Edit =
  | { kind: 'addTenant' }
  | { kind: 'addPolicy' }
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
    }
  | { kind: 'addGuard' | 'feature' | 'redact' | 'refuse' | 'removePolicy'; policy: string }
  | { kind: 'guardSettings' | 'removeGuard'; policy: string; index: number };

export type EditsProps = {
  edit: Edit;
  config: ConfigView;
  onChanged: () => void;
  onClose: () => void;
};

export default function Edits({ edit, config, onChanged, onClose }: EditsProps) {
  const shared = { config, onChanged, onClose };
  switch (edit.kind) {
    case 'addTenant':
      return <AddTenant {...shared} />;
    case 'addPolicy':
      return <AddPolicy {...shared} />;
    case 'models':
      return <TenantModels {...shared} tenant={edit.tenant} />;
    case 'policy':
      return <TenantPolicy {...shared} tenant={edit.tenant} />;
    case 'dataClass':
      return <TenantDataClass {...shared} tenant={edit.tenant} />;
    case 'limits':
      return <TenantLimits {...shared} tenant={edit.tenant} />;
    case 'showCosts':
      return <ShowCosts {...shared} tenant={edit.tenant} />;
    case 'userHeader':
      return <UserHeader {...shared} tenant={edit.tenant} />;
    case 'removeBudget':
      return <RemoveBudget {...shared} tenant={edit.tenant} />;
    case 'removeTenant':
      return <RemoveTenant {...shared} tenant={edit.tenant} />;
    case 'addGuard':
      return <AddGuard {...shared} policy={edit.policy} />;
    case 'feature':
      return <PolicyFeature {...shared} policy={edit.policy} />;
    case 'redact':
    case 'refuse':
      return <PolicyDetector {...shared} policy={edit.policy} rule={edit.kind} />;
    case 'removePolicy':
      return <RemovePolicy {...shared} policy={edit.policy} />;
    case 'guardSettings':
      return <GuardSettings {...shared} policy={edit.policy} index={edit.index} />;
    case 'removeGuard':
      return <RemoveGuard {...shared} policy={edit.policy} index={edit.index} />;
  }
}

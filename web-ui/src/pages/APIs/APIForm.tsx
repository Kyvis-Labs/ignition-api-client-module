import React from 'react';
import { UseFormReturn } from 'react-hook-form';
import { Card, FormControlInput, Checkbox, TextInput } from '@inductiveautomation/ignition-web-ui';
import { getAPIClientPageStyles } from '../_APIClient.styles';
import ConfigurationEditor from './builder/ConfigurationEditor';

const APIForm = ({ isEdit, context }: { isEdit: boolean; context: UseFormReturn }) => {
  const {
    classes: { acDrawerCard },
  } = getAPIClientPageStyles();

  return (
    <div>
      <Card title={'GENERAL'} className={acDrawerCard} required={true}>
        {!isEdit && <FormControlInput input={<TextInput />} name={'name'} id={'name'} label={'Name *'} />}
        <FormControlInput
          input={<Checkbox label={'Sets whether the API is enabled or disabled within the Gateway'} />}
          name={'config.enabled'}
          id={'enabled'}
          label={'Enabled'}
        />
      </Card>
      <Card title={'CONFIGURATION'} className={acDrawerCard} required={true}>
        <ConfigurationEditor context={context} />
      </Card>
    </div>
  );
};

export default APIForm;

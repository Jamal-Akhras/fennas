export const imageCovering = {
  name: 'cover-images',
  label: 'Hide sensitive text in images',
  description: 'image text covering',
};

const standardFeatures = [
  { name: 'remote-images', description: 'images by URL' },
  { name: 'remote-documents', description: 'documents by URL' },
  { name: 'provider-files', description: 'files held by the provider' },
  { name: 'web-search', description: 'web search' },
  { name: 'unreviewed-fields', description: 'fields and betas Fennas has not reviewed' },
  { name: 'unread-attachments', description: 'images and PDFs sent without being read' },
];

export const features = [...standardFeatures, imageCovering];

export const featureOptions = [
  ...standardFeatures.map(({ name, description }) => ({
    value: name,
    label: `${name} (${description})`,
  })),
  { label: 'Beta features', options: [{ value: imageCovering.name, label: imageCovering.label }] },
];

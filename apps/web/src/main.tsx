import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { PortalRoot } from './app/PortalRoot';
import './app/styles.css';

const root = document.getElementById('root');

if (!root) {
  throw new Error('Customer Portal root is missing');
}

createRoot(root).render(
  <StrictMode>
    <PortalRoot />
  </StrictMode>,
);

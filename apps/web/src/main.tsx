import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { PortalRoot } from './app/PortalRoot';
import './app/styles.css';
import './shared/ui/motion.css';

const root = document.getElementById('root');

if (!root) {
  throw new Error('Customer Portal root is missing');
}

const Portal =
  import.meta.env.VITE_COMMERCE_DEMO === 'true'
    ? (await import('./features/commerce/CommercePortal')).CommercePortal
    : PortalRoot;

createRoot(root).render(
  <StrictMode>
    <Portal />
  </StrictMode>,
);

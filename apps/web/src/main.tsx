import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { App } from './app/App';
import type { PortalPages } from './app/App';
import {
  DiscoveryHome,
  DiscoverySearch,
} from './features/discovery/SearchPages';
import { ActivatePage } from './features/registration/ActivatePage';
import { RegisterPage } from './features/registration/RegisterPage';
import './app/styles.css';

const pages: PortalPages = {
  home: DiscoveryHome,
  search: DiscoverySearch,
  register: RegisterPage,
  activate: ActivatePage,
};

const root = document.getElementById('root');

if (!root) {
  throw new Error('Customer Portal root is missing');
}

createRoot(root).render(
  <StrictMode>
    <App pages={pages} />
  </StrictMode>,
);

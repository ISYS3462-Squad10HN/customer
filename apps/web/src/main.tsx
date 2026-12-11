import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { App } from './app/App';
import { ProviderRoomsPage } from './features/discovery/ProviderRoomsPage';
import { RoomDetailsPage } from './features/discovery/RoomDetailsPage';
import {
  DiscoveryHome,
  DiscoverySearch,
} from './features/discovery/SearchPages';
import './app/styles.css';

const root = document.getElementById('root');

if (!root) {
  throw new Error('Customer Portal root is missing');
}

createRoot(root).render(
  <StrictMode>
    <App
      pages={{
        home: DiscoveryHome,
        search: DiscoverySearch,
        providerRooms: ProviderRoomsPage,
        room: RoomDetailsPage,
      }}
    />
  </StrictMode>,
);

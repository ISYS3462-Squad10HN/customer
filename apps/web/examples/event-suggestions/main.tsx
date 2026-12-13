import { useState } from 'react';
import { createRoot } from 'react-dom/client';
import { EventSuggestionInbox } from '../../src/features/event-suggestions/EventSuggestionInbox';
import type { InboxNotification } from '../../src/features/event-suggestions/EventSuggestionInbox';
import { StayPreview } from '../StayPreview';

const fixture: InboxNotification = {
  notificationId: '0194e08c-8a21-7bd0-8c15-1e33cb4d2001',
  type: 'EVENT_ROOMS_SUGGESTED',
  event: {
    name: 'Seoul Spring Festival',
    city: 'Seoul',
    country: 'KR',
    cityCode: 'KR-SEL',
    startDate: '2027-04-12',
  },
  topProviders: [
    {
      providerId: 'prv-11223344-5566-7788-99aa-bbccddeeff00',
      name: 'Riverside Seoul Hotel',
      accommodationProviderName: 'Seoul Hospitality Group',
      type: 'HOTEL',
      pricePerNight: 52,
      overallRating: 4.9,
    },
    {
      providerId: 'prv-99887766-5544-3322-1100-ffeeddccbbaa',
      name: 'Hangang Garden Resort',
      accommodationProviderName: 'Hangang Heritage Stays',
      type: 'RESORT',
      pricePerNight: 78,
      overallRating: 4.8,
    },
  ],
};

function EventSuggestionFixture() {
  const [result, setResult] = useState('2');
  const { topProviders, ...event } = fixture;
  const notification = {
    ...event,
    ...(result === 'omitted'
      ? {}
      : { topProviders: topProviders?.slice(0, Number(result)) }),
  };
  const snapshot = result === 'empty' ? [] : [notification, notification];

  return (
    <StayPreview label="Local inbox preview">
      <header className="rs-stay-heading" data-scene="seoul">
        <h1>Inbox</h1>
      </header>
      <EventSuggestionInbox notifications={snapshot} />
      <div className="stay-preview__controls">
        <label className="rs-stay-actions">
          Fixture results{' '}
          <select
            className="rs-field"
            value={result}
            onChange={(event) => setResult(event.currentTarget.value)}
          >
            <option value="2">Two providers</option>
            <option value="1">One provider</option>
            <option value="0">No available providers</option>
            <option value="omitted">Recommendations omitted</option>
            <option value="empty">Empty inbox</option>
          </select>
        </label>
      </div>
    </StayPreview>
  );
}

const root = document.getElementById('root');
if (root) {
  createRoot(root).render(<EventSuggestionFixture />);
}

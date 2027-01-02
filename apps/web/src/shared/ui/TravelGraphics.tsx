const icons = {
  phone:
    'M8 3h8a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H8a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2Zm3 14h2',
  inbox: 'M3 5h18v14H3Zm0 0 9 7 9-7',
  account:
    'M12 11a4 4 0 1 0 0-8 4 4 0 0 0 0 8ZM4 21v-2a6 6 0 0 1 6-6h4a6 6 0 0 1 6 6v2Z',
  stay: 'M3 19V6m0 10h18v3M3 13h8V9h6a4 4 0 0 1 4 4v3M8 10a1 1 0 1 1-2 0 1 1 0 0 1 2 0Z',
  place:
    'M19 10c0 5-7 11-7 11S5 15 5 10a7 7 0 1 1 14 0ZM15 10a3 3 0 1 1-6 0 3 3 0 1 1 6 0Z',
  luggage:
    'M8 6V4q0-2 2-2h4q2 0 2 2v2M6 6h12q2 0 2 2v10q0 2-2 2H6q-2 0-2-2V8q0-2 2-2ZM9 10v6m6-6v6M7 20v2m10-2v2',
  sail: 'M12 3v11H4ZM16 8l4 6h-4ZM2 17h20l-3 4H5Z',
  compass:
    'M22 12a10 10 0 1 1-20 0 10 10 0 1 1 20 0ZM16 8l-2.5 5.5L8 16l2.5-5.5Z',
  ticket: 'M3 5h18v4a3 3 0 0 0 0 6v4H3v-4a3 3 0 0 0 0-6ZM14 5v2m0 4v2m0 4v2',
  signOut: 'M10 3H6a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h4M16 17l5-5-5-5M21 12H9',
};

export type TravelSymbol = keyof typeof icons;

export function TravelIcon({ name }: { name: TravelSymbol }) {
  return (
    <svg
      width="24"
      height="24"
      viewBox="0 0 24 24"
      stroke="currentColor"
      strokeWidth="1.8"
      strokeLinecap="round"
      strokeLinejoin="round"
      fill="none"
      aria-hidden="true"
      focusable="false"
    >
      <path d={icons[name]} />
    </svg>
  );
}

const scenes = {
  empty: (
    <g transform="rotate(-12 87 57)">
      <path
        d="M105 73l23 23"
        stroke="#337e79"
        strokeWidth="12"
        strokeLinecap="round"
      />
      <circle cx="84" cy="52" r="30" fill="#09564f" stroke="#85bbb2" />
      <circle cx="84" cy="52" r="24" fill="#e2f2eb" />
      <path fill="#63aaa0" d="M62 61l14-14 6 6 9-12 16 17a24 24 0 0 1-45 3" />
      <path fill="#fff" d="m83 52 8-11 8 9-6-2-2 3-2-3z" />
      <path fill="#ed994e" d="M81 37a5 5 0 1 1-10 0 5 5 0 0 1 10 0" />
    </g>
  ),
  loading: (
    <g>
      <path
        d="M30 72c40 5 53-51 28-47-27 4 1 50 52 11"
        stroke="currentColor"
        strokeDasharray="3 5"
        strokeLinecap="round"
        strokeWidth="2"
        fill="none"
      />
      <path fill="#09564f" d="M92 31l65-18-21 51-15-15-11 7 2-14z" />
      <path fill="#eff9f5" d="m92 31 65-18-45 29z" />
      <path fill="#70b9ad" d="m110 56 2-14 45-29-39 33z" />
    </g>
  ),
  error: (
    <g>
      <path fill="#337e79" d="M48 95l17-17 20 3 19-6 26 20z" />
      <path fill="#fff4db" d="m75 82 6-42h18l6 42z" />
      <path fill="#df774a" d="m79 52 21-6 2 10-24 7zm-3 21 27-8 2 10-30 8z" />
      <path
        d="M79 40V25h22v15M74 40h32M90 16v-6"
        stroke="#073e39"
        fill="#ffcf94"
        strokeWidth="4"
        strokeLinejoin="round"
        strokeLinecap="round"
      />
      <path fill="#337e79" d="M73 26l17-13 17 13z" />
      <path d="M69 32 43 25v14zm42 0 26-7v14z" fill="#ffcf94" />
    </g>
  ),
};

export type TravelState = keyof typeof scenes;

// The caller owns the status message and any recovery action.
export function TravelIllustration({ state }: { state: TravelState }) {
  return (
    <svg
      width="180"
      height="110"
      viewBox="0 0 180 110"
      aria-hidden="true"
      focusable="false"
    >
      <circle cx="112" cy="50" r="36" fill="#ffcf94" />
      <path fill="#85bbb2" d="M8 85q27-11 45-23l36 17 42-23 41 29z" />
      <path fill="#408981" d="m8 85 28-6 24-10 38 14 35-15 39 17z" />
      <path
        d="M9 85h162m-145 6h26m7 6h21m54-5h19m-45 9h18"
        stroke="#68b4aa"
        strokeWidth="2"
        strokeLinecap="round"
      />
      {scenes[state]}
    </svg>
  );
}

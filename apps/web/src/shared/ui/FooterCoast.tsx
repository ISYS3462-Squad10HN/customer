import { useId } from 'react';

export function FooterCoast() {
  const id = useId();
  return (
    <svg
      className="footer-coast"
      viewBox="0 0 360 146"
      aria-hidden="true"
      focusable="false"
    >
      <defs>
        <radialGradient id={`${id}-dusk`}>
          <stop stopColor="#ffc88c" stopOpacity=".38" />
          <stop offset="1" stopColor="#ffc88c" stopOpacity="0" />
        </radialGradient>
        <linearGradient id={`${id}-sea`} x2="0" y2="1">
          <stop stopColor="#71c2b6" stopOpacity=".53" />
          <stop offset="1" stopColor="#0c4748" stopOpacity="0" />
        </linearGradient>
        <linearGradient id={`${id}-edges`}>
          <stop stopColor="white" stopOpacity="0" />
          <stop offset=".13" stopColor="white" />
          <stop offset=".8" stopColor="white" />
          <stop offset="1" stopColor="white" stopOpacity="0" />
        </linearGradient>
        <mask id={`${id}-shore`}>
          <path fill={`url(#${id}-edges)`} d="M0 0H360V146H0z" />
        </mask>
      </defs>
      <g mask={`url(#${id}-shore)`}>
        <g className="footer-sun">
          <circle cx="210" cy="72" r="81" fill={`url(#${id}-dusk)`} />
          <circle cx="210" cy="72" r="34" fill="#ffd09b" />
        </g>
        <path
          fill="#609892"
          d="M0 87Q68 82 98 58L134 25l12 1 11 13 18 16 23 16 26 10 34 3 16-8 35-3 51 14v12H0Z"
        />
        <path
          fill="#e8efe0"
          d="M100 57l34-32 12 1 11 13 18 16-21-12 3 7-13-13 1 7-7-9-10 14 3-10-14 12 5-9Z"
        />
        <path
          fill="#356e6b"
          d="M15 85Q95 73 134 38L123 58l9-7-14 18 27-21-11 18 11-7 10 14 22 7-4-7 35 17H0Z"
        />
        <path
          fill="#204f53"
          d="m0 55 50 6 29 11 23 2 24 9 47 5 8 6H0ZM218 91l35-14 25-1 24-11 10 1 48-24v53H209Z"
        />
        <path fill={`url(#${id}-sea)`} d="M0 89H360V146H0Z" />
        <path
          stroke="#ffe0ab"
          strokeLinecap="round"
          d="M192 90h41m-49 3h15m7 0h18m-34 4h29m-19 4h33m-48 4h16m6 0h12m-22 6h25m-20 6h10m-18 7h9"
        />
        <path
          fill="#10383c"
          d="m0 64 37 6 29 12 27 1 11 6 40 6-28 3-116 5ZM360 70l-32-4-17 9-25 2-17 9-28 7 42 1 13 4 64 3Z"
        />
        <path
          d="M48 107h76m-54 6h16m27 4h55m-20 6h24m53 8h37m-22-24h51m-21 7h32m-189 19h22"
          stroke="#8ac7ba"
          opacity=".65"
        />
        <g className="footer-boat">
          <path fill="#ffefcf" d="M157 108V80l-16 28Zm3 0V90l9 18Z" />
          <path fill="#072f32" d="m136 110 39-1-6 6h-26Z" />
        </g>
        <path
          d="M243 34q5-2 9 2 1-6 8-8m8 16q4-2 7 1 1-5 6-6m-47-21q4-1 6 2 1-4 5-5"
          fill="none"
          stroke="#ffebc9"
          strokeWidth="1.6"
          strokeLinecap="round"
        />
      </g>
    </svg>
  );
}

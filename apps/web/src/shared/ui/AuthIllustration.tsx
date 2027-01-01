import { FooterCoast } from './FooterCoast';

function Sparkle({ className }: { className: string }) {
  return (
    <svg
      className={className}
      viewBox="0 0 24 24"
      aria-hidden="true"
      focusable="false"
    >
      <path d="M12 0c.9 6.6 4.5 10.6 12 12-7.5 1.4-11.1 5.4-12 12-.9-6.6-4.5-10.6-12-12 7.5-1.4 11.1-5.4 12-12Z" />
    </svg>
  );
}

/**
 * The account pages use the footer coast alongside the portal tagline.
 */
export function AuthIllustration() {
  return (
    <div className="auth-art">
      <div className="auth-art__scene" aria-hidden="true">
        <span className="auth-art__ring" />
        <Sparkle className="auth-art__spark auth-art__spark--high" />
        <Sparkle className="auth-art__spark auth-art__spark--low" />
        <span className="auth-art__dot auth-art__dot--start" />
        <span className="auth-art__dot auth-art__dot--end" />
        <div className="auth-art__window">
          <FooterCoast />
        </div>
      </div>
      <p className="auth-art__caption">
        Find your <em>next stay.</em>
      </p>
    </div>
  );
}

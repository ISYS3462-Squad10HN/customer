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
 * The account pages' scene: the footer coast in a round window, with the brand and the
 * destinations. Decorative apart from the caption, which repeats what the portal offers.
 */
export function AuthIllustration() {
  return (
    <div className="auth-art">
      <img
        className="auth-art__brand"
        src="/brand/wordmark-light.svg"
        width="160"
        height="30"
        alt=""
      />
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
        Stays in <em>Japan</em> &amp; <em>South Korea</em>
      </p>
    </div>
  );
}

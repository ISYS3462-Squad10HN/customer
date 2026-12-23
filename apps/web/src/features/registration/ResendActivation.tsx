import { EmailRequestForm } from './EmailRequestForm';
import type { ResendFlow } from './registrationFlow';

/**
 * Requests another activation link (CP-REG-S03). The answer is the same for every valid email, so
 * the page never says whether an account exists.
 */
export function ResendActivation({ flow }: { flow: ResendFlow }) {
  return (
    <EmailRequestForm
      flow={flow}
      button="Send new link"
      confirmation={(email) => (
        <>
          If {email} has an account that needs activation, we’ll send a new
          link. Older links may stop working, so use the newest email.
        </>
      )}
    >
      <h2 className="registration__subheading">Get a new link</h2>
    </EmailRequestForm>
  );
}

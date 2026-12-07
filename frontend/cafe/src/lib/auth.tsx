import type { ComponentProps } from "react";
import { SignIn, SignUp, useAuth, useClerk, useUser } from "@clerk/react";
import { publishableKeyFromHost } from "@clerk/react/internal";

export const clerkProxyUrl = import.meta.env.VITE_CLERK_PROXY_URL || undefined;

const rawPublishableKey = import.meta.env.VITE_CLERK_PUBLISHABLE_KEY?.trim() || "";

export const clerkPubKey = clerkProxyUrl
  ? publishableKeyFromHost(window.location.hostname, rawPublishableKey || undefined)
  : rawPublishableKey;

export const isClerkConfigured = Boolean(clerkPubKey);

export function useAppAuth() {
  if (!isClerkConfigured) {
    return { isLoaded: true, isSignedIn: false, userId: null as string | null };
  }
  return useAuth();
}

export function useAppUser() {
  if (!isClerkConfigured) {
    return { isLoaded: true, isSignedIn: false, user: null };
  }
  return useUser();
}

export function useAppClerk() {
  if (!isClerkConfigured) {
    return {
      signOut: async () => {},
      addListener: (_cb: (resources: { user?: { id?: string | null } | null }) => void) => () => {},
    };
  }
  return useClerk();
}

function AuthSetupNotice({ mode }: { mode: "sign-in" | "sign-up" }) {
  return (
    <div className="bg-[#f4ece1] w-[400px] max-w-full border-[3px] border-[#3a2416] p-5 text-[#3a2416] shadow-[6px_6px_0_#3a2416]">
      <h2 className="font-pixel text-xl">
        {mode === "sign-in" ? "Guest counter mode" : "Accounts not connected yet"}
      </h2>
      <p className="mt-2 text-sm text-[#6b4a34]">
        You can browse the menu, hang out with the pet baristas, and place practice orders as a guest right now.
      </p>
      <p className="mt-2 text-xs text-[#6b4a34]">
        To enable customer accounts and admin sign-in on this deployment, add your Clerk keys in Vercel and Railway.
      </p>
    </div>
  );
}

export function AppSignIn(props: ComponentProps<typeof SignIn>) {
  if (!isClerkConfigured) return <AuthSetupNotice mode="sign-in" />;
  return <SignIn {...props} />;
}

export function AppSignUp(props: ComponentProps<typeof SignUp>) {
  if (!isClerkConfigured) return <AuthSetupNotice mode="sign-up" />;
  return <SignUp {...props} />;
}

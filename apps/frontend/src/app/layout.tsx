import type { Metadata } from "next";
import { Geist, Geist_Mono, Playfair_Display } from "next/font/google";
import "./globals.css";

const geistSans = Geist({
  variable: "--font-geist-sans",
  subsets: ["latin"],
  weight: ["400", "500", "600"],
});

const geistMono = Geist_Mono({
  variable: "--font-geist-mono",
  subsets: ["latin"],
  weight: ["400", "500"],
});

const playfairDisplay = Playfair_Display({
  variable: "--font-quill-brand",
  subsets: ["latin"],
  style: ["normal"],
  weight: ["600", "700"],
});

export const metadata: Metadata = {
  title: "Quill — Evidence-Driven Code Intelligence & PR Review",
  description:
    "Know what changed. Understand what it affects. Verify what matters. Show the evidence.",
};

export default function RootLayout({
  children,
}: Readonly<{
  children: React.ReactNode;
}>) {
  return (
    <html
      lang="en"
      className={`${geistSans.variable} ${geistMono.variable} ${playfairDisplay.variable} dark`}
    >
      <body className="min-h-screen bg-black font-sans text-[#F5F5F7] antialiased">
        {children}
      </body>
    </html>
  );
}

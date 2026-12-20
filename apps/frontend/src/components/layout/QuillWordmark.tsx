"use client";

import TechText from "@/components/TechText";

export function QuillWordmark() {
  return (
    <span className="relative block h-8 w-[86px] shrink-0">
      <TechText
        text="Quill"
        fontWeight={600}
        fontSize={24}
        letterSpacing={-0.02}
        align="left"
        color="#F5F5F7"
        accentColor="#0A84FF"
        reveal="letter"
        dashLength={4}
        dashGap={2}
        specks={15}
        intro="none"
        introDuration={2}
        clickKick
        guides={false}
        labels={false}
        className="quill-brand-font"
      />
    </span>
  );
}

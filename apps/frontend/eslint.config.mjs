import nextVitals from "eslint-config-next/core-web-vitals";
import nextTs from "eslint-config-next/typescript";

const eslintConfig = [
  ...nextVitals,
  ...nextTs,
  {
    files: [
      "src/components/Aurora.tsx",
      "src/components/CountUp.tsx",
      "src/components/Dock.tsx",
      "src/components/Magnet.tsx",
      "src/components/SplitText.tsx",
      "src/components/SpotlightCard.tsx",
      "src/components/TextType.tsx",
    ],
    rules: {
      "react-hooks/refs": "off",
      "react-hooks/set-state-in-effect": "off",
    },
  },
  {
    ignores: [".next/**", "out/**", "build/**", "next-env.d.ts"],
  },
];

export default eslintConfig;

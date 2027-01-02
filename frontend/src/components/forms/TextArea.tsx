import { ComponentProps } from "react";
import "./FormField.scss";

export type TextAreaProps = ComponentProps<"textarea"> & {
  size?: "default" | "compact";
  monospace?: boolean;
  invalid?: boolean;
  fullWidth?: boolean;
};

const TextArea = ({
  size = "default",
  monospace = false,
  invalid = false,
  fullWidth = false,
  className,
  ...props
}: TextAreaProps) => {
  const classes = [
    "text-area",
    size === "compact" && "text-area--compact",
    monospace && "text-area--mono",
    invalid && "text-area--invalid",
    fullWidth && "text-area--full-width",
    className,
  ]
    .filter(Boolean)
    .join(" ");

  return <textarea className={classes} {...props} />;
};

export default TextArea;

import { ComponentProps } from "react";
import "./FormField.scss";

export type TextFieldProps = Omit<ComponentProps<"input">, "size"> & {
  size?: "default" | "compact";
  monospace?: boolean;
  invalid?: boolean;
  fullWidth?: boolean;
};

const TextField = ({
  type = "text",
  size = "default",
  monospace = false,
  invalid = false,
  fullWidth = false,
  className,
  ...props
}: TextFieldProps) => {
  const classes = [
    "text-field",
    size === "compact" && "text-field--compact",
    monospace && "text-field--mono",
    invalid && "text-field--invalid",
    fullWidth && "text-field--full-width",
    className,
  ]
    .filter(Boolean)
    .join(" ");

  return <input type={type} className={classes} {...props} />;
};

export default TextField;

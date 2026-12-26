variable "domain" {
  description = "Domain identity of SES that the mail is sent from."
  type        = string
}

variable "from" {
  description = "MAIL_FROM of worker, the only sender the task role of worker may use."
  type        = string

  validation {
    condition     = can(regex("^[^@\\s]+@[^@\\s]+$", var.from)) && endswith(var.from, "@${var.domain}")
    error_message = "A mail address of the domain, such as no-reply@idp.example.com, as SES sends for that identity alone."
  }
}

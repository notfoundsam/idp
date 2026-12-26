mock_provider "aws" {
  override_during = plan

}

override_resource {
  target          = aws_sesv2_email_identity.domain
  override_during = plan
  values = {
    arn = "arn:aws:ses:eu-central-1:111111111111:identity/idp.example.com"
  }
}

variables {
  domain = "idp.example.com"
  from   = "no-reply@idp.example.com"
}

run "ses_sends_for_the_domain_with_its_own_dkim_keys" {
  command = plan

  assert {
    condition     = aws_sesv2_email_identity.domain.email_identity == "idp.example.com"
    error_message = "The identity of SES is not the domain of the environment, so worker sends nothing."
  }

  assert {
    condition     = one(aws_sesv2_email_identity.domain.dkim_signing_attributes).next_signing_key_length == "RSA_2048_BIT"
    error_message = "SES signs with a DKIM key shorter than 2048 bits."
  }

  assert {
    condition     = output.identity_arn == "arn:aws:ses:eu-central-1:111111111111:identity/idp.example.com" && output.from == "no-reply@idp.example.com"
    error_message = "worker gets the right to send for another identity, or another sender."
  }
}

run "a_sender_outside_the_domain_refused" {
  command = plan

  variables {
    from = "no-reply@other.example.com"
  }

  expect_failures = [var.from]
}

run "a_sender_that_is_no_address_refused" {
  command = plan

  variables {
    from = "idp.example.com"
  }

  expect_failures = [var.from]
}

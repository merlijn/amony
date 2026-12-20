package nl.amony.modules.auth.api

import cats.Functor
import cats.data.EitherT
import sttp.capabilities.fs2.Fs2Streams
import sttp.tapir.Endpoint

import nl.amony.platform.tapir.Routes
import nl.amony.platform.tapir.error.SecurityError

def securedServerLogic[F[_], E >: SecurityError, I, O](
  endpoint: Endpoint[SecurityInput, I, E, O, Fs2Streams[F]],
  requiredPermission: Option[Permission] = None
)(logic: Principal => I => F[Either[E, O]])(using registry: Routes[F], security: ApiSecurity): Unit =
  val serverEndpoint = endpoint.serverSecurityLogicPure[Principal, F](security.authorize(requiredPermission)).serverLogic(logic)
  registry.add(serverEndpoint)

def securedServerLogic[F[_], E >: SecurityError, I, O](
  endpoint: Endpoint[SecurityInput, I, E, O, Fs2Streams[F]],
  requiredPermission: Permission
)(logic: Principal => I => F[Either[E, O]])(using registry: Routes[F], security: ApiSecurity): Unit =
  securedServerLogic(endpoint, Some(requiredPermission))(logic)

def securedServerLogic[F[_], E >: SecurityError, SI, I, O](
  endpoint: Endpoint[SI, I, E, O, Fs2Streams[F]],
  authorize: SI => Either[SecurityError, Principal]
)(logic: Principal => I => F[Either[E, O]])(using registry: Routes[F]): Unit =
  val serverEndpoint = endpoint.serverSecurityLogicPure[Principal, F](authorize).serverLogic(logic)
  registry.add(serverEndpoint)

def securedServerLogicT[F[_]: Functor, E >: SecurityError, LogicError <: E, I, O](
  endpoint: Endpoint[SecurityInput, I, E, O, Fs2Streams[F]],
  requiredPermission: Option[Permission] = None
)(logic: Principal => I => EitherT[F, LogicError, O])(using registry: Routes[F], security: ApiSecurity): Unit =
  securedServerLogic(endpoint, requiredPermission)(auth => input => logic(auth)(input).leftMap[E](identity).value)

def securedServerLogicT[F[_]: Functor, E >: SecurityError, LogicError <: E, I, O](
  endpoint: Endpoint[SecurityInput, I, E, O, Fs2Streams[F]],
  requiredPermission: Permission
)(logic: Principal => I => EitherT[F, LogicError, O])(using registry: Routes[F], security: ApiSecurity): Unit =
  securedServerLogicT(endpoint, Some(requiredPermission))(logic)

def securedServerLogicT[F[_]: Functor, E >: SecurityError, LogicError <: E, SI, I, O](
  endpoint: Endpoint[SI, I, E, O, Fs2Streams[F]],
  authorize: SI => Either[SecurityError, Principal]
)(logic: Principal => I => EitherT[F, LogicError, O])(using registry: Routes[F]): Unit =
  securedServerLogic(endpoint, authorize)(auth => input => logic(auth)(input).leftMap[E](identity).value)
